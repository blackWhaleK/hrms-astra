import { elapsed, timestamp } from './traceTiming.js'

const ANSWERED = new Set(['APPROVED', 'REJECTED', 'EXPIRED', 'CONSUMED'])

export function traceWaterfall(trace) {
  const turns = new Map()
  const requests = []
  const requestsBySeq = new Map()
  const messages = []
  const pendingInputs = []
  const entries = trace?.integrityStatus === 'VERIFIED' ? trace.entries : []
  for (const entry of entries) {
    const { event, context, message } = entry
    if (message) messages.push({ seq: event.seq, ...message })
    // 首问先于 turn/start 在同批认领，只有轮内插话自带 turn。不能把压缩摘要当作新输入。
    if (!context?.turn) {
      if (event.type === 'user/message' && message) pendingInputs.push(entry)
      continue
    }
    if (!turns.has(context.turn)) turns.set(context.turn, {
      number: context.turn, inputs: [], revision: context.agentRevision, steps: new Map(), pauses: [], tools: new Map(),
      approvals: new Map(), run: { active: null, elapsed: null },
    })
    const turn = turns.get(context.turn)
    const at = timestamp(event.at)
    turn.lastAt = at
    if (event.type === 'user/message' && message) turn.inputs.push(entry)
    if (event.type === 'turn/start') {
      if (context.trigger !== 'approval-resume') {
        turn.inputs.push(...pendingInputs.splice(0))
        turn.startEvent = event
        turn.selection = context.modelSelection
      }
      startTurn(turn, at, context.trigger)
    }
    if (event.type === 'turn/end') endTurn(turn, at, context.endReason)
    if (event.type === 'x/core/turn-revision-pin') turn.fromRevision = context.fromRevision
    if (!context.step) continue
    if (!turn.steps.has(context.step)) turn.steps.set(context.step, {
      number: context.step, nodes: [], run: { active: null, elapsed: null },
    })
    const step = turn.steps.get(context.step)
    const row = { at, event, context, message }
    recordStep(step, row, entry.request, { requests, requestsBySeq })
    if (event.type === 'decision/state') recordApproval(turn, step, row)
    if (context.toolUseId) recordTool(turn, step, row)
  }

  const axis = { start: timestamp(entries[0]?.event.at), end: timestamp(entries.at(-1)?.event.at) }
  const rounds = Array.from(turns.values(), finishTurn)
  let total = 0
  for (const turn of rounds) {
    turn.offset = total
    total += turn.run.elapsed ?? 0
  }
  return { turns: rounds, requests, messages, axis, activeAxis: { start: 0, end: total } }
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
        kind: 'request', seq: event.seq, at, request,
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
      if (step.latest?.sentAt != null) {
        step.latest.endedAt ??= at
        step.latest.output = row.message
      }
      break
  }
}

function recordApproval(turn, step, { at, event, context }) {
  const { decisionId, decisionStatus, toolName } = context
  if (!decisionId || !decisionStatus) return
  if (decisionStatus === 'PENDING' && !turn.approvals.has(decisionId)) {
    const tool = turn.tools.get(context.toolUseId)
    const node = {
      kind: 'approval', seq: event.seq, at, decisionId, toolName: toolName ?? tool?.toolName,
      states: [], status: decisionStatus,
    }
    turn.approvals.set(decisionId, node)
    tool?.decisions.push(node)
    step.nodes.push(node)
  }
  const node = turn.approvals.get(decisionId)
  node?.states.push({ seq: event.seq, status: decisionStatus, at })
  if (node && ANSWERED.has(decisionStatus)) {
    node.endedAt ??= at
    node.status = decisionStatus
  }
}

function recordTool(turn, step, { at, event, context, message }) {
  const { toolUseId, toolName } = context
  if (event.type === 'tool/call') {
    const node = { kind: 'tool', seq: event.seq, at, toolUseId, toolName, decisions: [] }
    turn.tools.set(toolUseId, node)
    step.nodes.push(node)
    return
  }
  const node = turn.tools.get(toolUseId)
  if (!node) return
  node.toolName ??= toolName
  if (event.type === 'effect/intent') node.effectStart = at
  if (event.type === 'effect/settled') node.effectEnd = at
  if (event.type === 'tool/result') {
    node.endedAt = at
    node.result = message?.text
  }
}

function finishTurn(turn) {
  // 未闭合回合只计到本次快照末条事件，不能把刷新前的墙钟时间算作模型耗时。
  if (turn.run.active != null) {
    turn.run.elapsed = (turn.run.elapsed ?? 0) + (elapsed(turn.run.active, turn.lastAt) ?? 0)
  }
  const steps = Array.from(turn.steps.values())
  for (const step of steps) {
    for (const node of step.nodes) {
      measureNode(node, turn, step)
    }
  }
  const pausedMs = turn.pauses.reduce((sum, pause) => sum + (elapsed(pause.start, pause.end) ?? 0), 0)
  return { ...turn, steps, paused: turn.pausedAt != null, pausedMs: turn.pauses.length ? pausedMs : null }
}

function measureNode(node, turn, step) {
  node.turn = turn.number
  node.step = step.number
  node.stepDuration = step.run.elapsed
  node.start = node.at
  node.end = node.endedAt
  if (node.kind === 'approval') {
    // 决策行单独呈现真实等待时间，不参与活跃轴累加。
    node.duration = elapsed(node.start, node.end)
    return
  }
  if (node.kind === 'tool') {
    node.effectMeasured = elapsed(node.effectStart, node.effectEnd) != null
    if (node.effectMeasured) {
      node.start = node.effectStart
      node.end = node.effectEnd
    }
  } else {
    node.start = node.sentAt ?? node.at
    if (node.sentAt == null) {
      node.duration = null
      return
    }
  }
  node.duration = durationWithoutPause(node.start, node.end, turn.pauses)
}

// 把墙钟时间投到每轮的活跃区间上，轮间空闲与每次挂起都只扣一次。
export function activeSpan(turn, node) {
  const offset = durationWithoutPause(turn.run.first, node.start, turn.pauses)
  if (offset == null) return {}
  const start = turn.offset + offset
  return { start, end: node.duration == null ? null : start + node.duration }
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
