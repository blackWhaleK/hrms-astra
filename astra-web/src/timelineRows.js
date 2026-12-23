export function timelineRows(timeline, previews) {
  const rows = []
  const openTools = new Map()
  const richResults = new Set(timeline.entries
    .filter(entry => entry.kind === 'uiView' || entry.kind === 'fileArtifact')
    .map(entry => entry.position.seq))
  for (const entry of timeline.entries) {
    if (entry.kind === 'todoPlan') continue
    if (entry.kind === 'toolProgress' && ['todo_write', 'ask_user_question'].includes(entry.toolName)) continue
    if (entry.kind === 'message' && !entry.text) continue
    if (entry.kind === 'toolProgress' && entry.status === 'STARTED') {
      openTools.set(entry.toolUseId, rows.length)
    } else if (entry.kind === 'toolProgress' && openTools.has(entry.toolUseId)) {
      const index = openTools.get(entry.toolUseId)
      rows[index] = richResults.has(entry.position.seq) ? null : { ...entry, position: rows[index].position }
      openTools.delete(entry.toolUseId)
      continue
    }
    rows.push(entry)
  }
  for (const revision of timeline.revisionChanges ?? []) {
    rows.push({ ...revision, kind: 'revisionChange' })
  }
  for (const [seq, text] of previews) {
    if (seq > timeline.headSeq) rows.push({ kind: 'message', position: { seq }, role: 'ASSISTANT', text, streaming: true })
  }
  return rows.filter(Boolean).sort((first, second) => first.position.seq - second.position.seq)
}

// 仅识别服务端附在尾部的文件引用。普通 JSON、非法路径或不完整的对象仍按用户原文显示。
export function splitAttachments(text) {
  const start = text.lastIndexOf('\n\n{"attachments":')
  const plain = { text, attachments: [] }
  if (start < 0) return plain
  try {
    const body = JSON.parse(text.slice(start))
    if (Object.keys(body).length !== 1 || !Array.isArray(body.attachments) || !body.attachments.length) return plain
    if (!body.attachments.every(validAttachment)) return plain
    return { text: text.slice(0, start), attachments: body.attachments }
  } catch {
    return plain
  }
}

function validAttachment(file) {
  if (typeof file?.path !== 'string' || !file.fileName || file.path.includes('\\')) return false
  const parts = file.path.split('/')
  return ['uploads', 'outputs'].includes(parts[0]) && parts.length > 1 && parts.at(-1) === file.fileName &&
    parts.every(part => part && part !== '..' && part !== '.')
}
