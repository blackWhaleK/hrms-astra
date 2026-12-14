const TIMELINE_EVENTS = new Set([
  'inbox', 'turn/start', 'turn/end', 'user/message', 'assistant/message', 'tool/call', 'tool/result',
  'decision/state', 'x/core/turn-revision-pin',
])

export function changesTimeline(type) {
  return TIMELINE_EVENTS.has(type)
}

export function appendDelta(previews, headSeq, { assistantSeq, offset, text }) {
  if (assistantSeq <= headSeq) return previews
  const previous = previews.get(assistantSeq) ?? ''
  // SSE 按连接有序。缺片、重传或延迟帧统一由完整账本正文收敛。
  if (offset !== previous.length) return previews
  return new Map(previews).set(assistantSeq, previous + text)
}

export function pendingPreviews(previews, headSeq) {
  return new Map([...previews].filter(([seq]) => seq > headSeq))
}

export function messageKinds(runState) {
  if (runState === 'IDLE') return ['PROMPT']
  if (runState === 'RUNNING') return ['STEER', 'FOLLOW_UP']
  if (runState === 'PARKED') return ['FOLLOW_UP']
  return []
}
