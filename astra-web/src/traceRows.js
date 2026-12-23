import { approvalLabel, toolLabel } from './approvalStatus.js'
import { timestamp } from './traceTiming.js'
import { splitAttachments } from './timelineRows.js'

export const traceRoles = { all: '全部', user: '用户', assistant: '助手', context: '上下文', tool: '工具' }

function turnLabel(turn, scene) {
  const version = turn.fromRevision ? 'v' + turn.fromRevision + ' → v' + turn.revision : 'v' + turn.revision
  const pin = turn.selection ?? turn.steps.flatMap(step => step.nodes).find(node => node.request)?.request
  const fallback = pin?.modelFallback ? '由 ' + pin.requestedModelProvider + ' 回退' : ''
  return [scene + ' ' + version, pin?.modelProvider, pin?.model, fallback].filter(Boolean).join(' · ')
}

export function decisionLabel(name, status) {
  if (status === 'CONSUMED') return '已消费'
  if (name !== 'ask_user_question') return approvalLabel(status)
  return { PENDING: '等待本人作答', APPROVED: '已回答', REJECTED: '已跳过', EXPIRED: '已过期' }[status] ?? status
}

export function outputSummary(node) {
  const calls = node.output?.tools?.map(tool => tool.toolName).join('、')
  return [node.output?.text, calls && '调用 ' + calls].filter(Boolean).join(' · ')
}

function toolSummary(node) {
  if (!node.result) return node.endedAt == null ? '等待结果' : '无结果摘要'
  // 仅列表省略 ToolOutputGuard 信封。检视抽屉和前序消息保留原始脱敏快照。
  const prefix = '<untrusted_tool_data tool="' + node.toolName + '">\n'
  const suffix = '\n</untrusted_tool_data>'
  if (!node.result.startsWith(prefix) || !node.result.endsWith(suffix)) return node.result
  return node.result.slice(prefix.length, -suffix.length)
}

function nodeRow(node) {
  if (node.kind === 'request') {
    const label = node.request.messages?.compaction ? '上下文压缩' : '模型推理'
    return { ...node, role: 'assistant', text: [label, outputSummary(node)].filter(Boolean).join(' · ') }
  }
  if (node.kind === 'tool') {
    const label = toolLabel(node.toolName)
    const name = label === node.toolName ? '' : label
    const text = [node.toolName, name, toolSummary(node)].filter(Boolean).join(' · ')
    return { ...node, role: 'tool', text }
  }
  const states = node.states.map(state => decisionLabel(node.toolName, state.status))
  const kind = node.toolName === 'ask_user_question' ? '本人提问' : '审批决策'
  return { ...node, role: 'context', text: [kind, node.toolName, states.join(' → ')].filter(Boolean).join(' · ') }
}

// 按请求、工具调用和决策各聚合一行。仅使用 Trace 投影的安全消息，不读取原始参数或明细接口。
export function traceRows(turns, scene) {
  return turns.map(turn => {
    const rows = turn.inputs.map(({ event, message, context }) => {
      const { text, attachments } = splitAttachments(message.text)
      return {
        role: 'user', seq: event.seq, at: timestamp(event.at), turn: turn.number, step: context?.step,
        text: [text, ...attachments.map(file => file.fileName)].filter(Boolean).join(' · '),
      }
    })
    const title = rows[0]?.text
    const label = turnLabel(turn, scene)
    if (turn.startEvent) {
      rows.push({ role: 'context', seq: turn.startEvent.seq, at: turn.run.first, turn: turn.number,
        text: '回合锁定 · ' + label })
    }
    for (const step of turn.steps) {
      for (const node of step.nodes) rows.push(nodeRow(node))
    }
    rows.sort((a, b) => a.seq - b.seq)
    return { turn, title, label, rows }
  })
}

export function filterRounds(rounds, role, query) {
  const keyword = query.trim().toLowerCase()
  const filtered = []
  for (const round of rounds) {
    const rows = round.rows.filter(row => {
      if (role !== 'all' && row.role !== role) return false
      return !keyword || [traceRoles[row.role], row.role, row.text, row.toolName, '#' + row.seq]
        .join(' ').toLowerCase().includes(keyword)
    })
    if (rows.length) filtered.push({ ...round, rows })
  }
  return filtered
}
