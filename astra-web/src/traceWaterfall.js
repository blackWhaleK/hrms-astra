import { elapsed, timestamp } from './traceTiming.js'

const ANSWERED = new Set(['APPROVED', 'REJECTED', 'EXPIRED', 'CONSUMED'])

export function traceWaterfall(trace) {
  const turns = new Map()
  const requests = []
  const requestsBySeq = new Map()
  const messages = []
  const entries = trace?.integrityStatus === 'VERIFIED' ? trace.entries : []
  for (const entry of entries) {
    const { event, context, message } = entry
    if (message) messages.push({ seq: event.seq, ...message })
    if (!context?.turn) continue
    if (!turns.has(context.turn)) turns.set(context.turn, {
      number: context.turn, revision: context.agentRevision, steps: new Map(), pauses: [], tools: new Map(),
      approvals: new Map(), run: { active: null, elapsed: null },
    })
    const turn = turns.get(context.turn)
    const at = timestamp(event.at)
    if (event.type === 'turn/start') startTurn(turn, at, context.trigger)
    if (event.type === 'turn/end') endTurn(turn, at, context.endReason)
    if (event.type === 'x/core/turn-revision-pin') turn.fromRevision = context.fromRevision
    if (!context.step) continue
    if (!turn.steps.has(context.step)) turn.steps.set(context.step, {
      number: context.step, nodes: [], run: { active: null, elapsed: null },
    })
    const step = turn.steps.get(context.step)
    const row = { at, event, context }
    recordStep(step, row, entry.request, { requests, requestsBySeq })
    if (event.type === 'decision/state') recordApproval(turn, step, row)
    if (context.toolUseId) recordTool(turn, step, row)
  }

  const dates = entries.map(entry => timestamp(entry.event.at)).filter(Number.isFinite)
  const axis = { start: dates[0] ?? null, end: dates.at(-1) ?? null }
  return { turns: Array.from(turns.values(), finishTurn), requests, messages, axis }
}

function startTurn(turn, at, trigger) {
  openSpan(turn.run, at)
  if (trigger === 'approval-resume' && turn.pausedAt != null) {
    turn.pauses.push({ start: turn.pausedAt, end: at })
    turn.pausedAt = null
    turn.endReason = null
  }
}

function endTurn(turn, at, reason) {
  closeSpan(turn.run, at)
  turn.endReason = reason
  if (reason === 'parked') turn.pausedAt = at
}

function openSpan(span, at) {
  span.first ??= at
  span.active = at
}

function closeSpan(span, at) {
  const duration = elapsed(span.active, at)
  if (duration != null) span.elapsed = (span.elapsed ?? 0) + duration
  span.active = null
  span.last = at
}

function recordStep(step, row, request, { requests, requestsBySeq }) {
  const { at, event, context } = row
  switch (event.type) {
    case 'step/start':
      openSpan(step.run, at)
      step.endReason = null
      break
    case 'step/end':
      closeSpan(step.run, at)
      step.endReason = context.endReason
      step.latest = null
      break
    case 'request/header': {
      if (!request) break
      const node = {
        kind: 'request', seq: event.seq, at, request, turn: context.turn, step: context.step,
      }
      requests.push(node)
      requestsBySeq.set(node.seq, node)
      step.nodes.push(node)
      step.latest = node
      break
    }
    case 'request/sent':
      if (step.latest && step.latest.sentAt == null) step.latest.sentAt = at
      break
    case 'cost/ledger': {
      const node = requestsBySeq.get(event.sourceEventSeqs?.[0])
      if (node?.request.usage?.settledSeq === event.seq) node.endedAt = at
      break
    }
    case 'assistant/message':
    case 'compaction/summary':
      if (step.latest?.sentAt != null) step.latest.endedAt ??= at
      break
  }
}

function recordApproval(turn, step, { at, event, context }) {
  const { decisionId, decisionStatus, toolName } = context
  if (!decisionId || !decisionStatus) return
  if (decisionStatus === 'PENDING' && !turn.approvals.has(decisionId)) {
    const node = { kind: 'approval', seq: event.seq, at, decisionId, toolName, status: decisionStatus }
    turn.approvals.set(decisionId, node)
    step.nodes.push(node)
  }
  const node = turn.approvals.get(decisionId)
  if (node && ANSWERED.has(decisionStatus)) {
    node.endedAt ??= at
    node.status = decisionStatus
  }
}

function recordTool(turn, step, { at, event, context }) {
  const { toolUseId, toolName } = context
  if (event.type === 'tool/call') {
    const node = { kind: 'tool', seq: event.seq, at, toolUseId, toolName }
    turn.tools.set(toolUseId, node)
    step.nodes.push(node)
    return
  }
  const node = turn.tools.get(toolUseId)
  if (!node) return
  node.toolName ??= toolName
  if (event.type === 'effect/intent') node.effectStart = at
  if (event.type === 'effect/settled') node.effectEnd = at
  if (event.type === 'tool/result') node.endedAt = at
}

function finishTurn(turn) {
  const steps = Array.from(turn.steps.values())
  for (const step of steps) {
    for (const node of step.nodes) {
      if (node.kind === 'tool') {
        const measured = elapsed(node.effectStart, node.effectEnd)
        node.start = measured == null ? node.at : node.effectStart
        node.end = measured == null ? node.endedAt : node.effectEnd
        node.effectMeasured = measured != null
        node.duration = durationWithoutPause(node.start, node.end, turn.pauses)
      } else {
        node.start = node.kind === 'request' ? node.sentAt ?? node.at : node.at
        node.end = node.endedAt
        node.duration = node.kind === 'request' && node.sentAt == null ? null : elapsed(node.start, node.end)
      }
    }
  }
  return { ...turn, steps, paused: turn.pausedAt != null,
    pausedMs: turn.pauses.length ? turn.pauses.reduce((sum, pause) => sum + (elapsed(pause.start, pause.end) ?? 0), 0) : null }
}

function durationWithoutPause(start, end, pauses) {
  const total = elapsed(start, end)
  if (total == null) return null
  const excluded = pauses.reduce((sum, pause) => {
    const overlap = elapsed(Math.max(start, pause.start), Math.min(end, pause.end))
    return sum + (overlap ?? 0)
  }, 0)
  return Math.max(0, total - excluded)
}

export function requestMessages(messages, node) {
  return messages.filter(message => message.seq >= (node.request.messages?.fromSeq ?? 1) && message.seq < node.seq)
}
