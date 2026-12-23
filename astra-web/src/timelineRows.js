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
    if (seq > timeline.headSeq) rows.push({ kind: 'message', position: { seq }, role: 'ASSISTANT', text })
  }
  return rows.filter(Boolean).sort((first, second) => first.position.seq - second.position.seq)
}
