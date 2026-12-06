const MAX_LCS_CELLS = 2_000_000

function lines(text) {
  return text === '' ? [] : text.replace(/\r\n?/g, '\n').split('\n')
}

export function lineDiff(beforeText, afterText) {
  const before = lines(beforeText)
  const after = lines(afterText)
  let prefix = 0
  while (prefix < before.length && prefix < after.length && before[prefix] === after[prefix]) prefix++
  let beforeEnd = before.length
  let afterEnd = after.length
  while (beforeEnd > prefix && afterEnd > prefix && before[beforeEnd - 1] === after[afterEnd - 1]) {
    beforeEnd--
    afterEnd--
  }

  const oldMiddle = before.slice(prefix, beforeEnd)
  const newMiddle = after.slice(prefix, afterEnd)
  const rows = before.slice(0, prefix).map(text => ({ type: 'same', text }))
  const coarse = oldMiddle.length > 0 && newMiddle.length > 0 &&
    (oldMiddle.length + 1) * (newMiddle.length + 1) > MAX_LCS_CELLS
  if (coarse || !oldMiddle.length || !newMiddle.length) {
    appendChanges(rows, oldMiddle, newMiddle)
  } else {
    appendLcs(rows, oldMiddle, newMiddle)
  }
  for (const text of before.slice(beforeEnd)) rows.push({ type: 'same', text })

  let oldLine = 0
  let newLine = 0
  for (const row of rows) {
    row.oldLine = row.type === 'add' ? null : ++oldLine
    row.newLine = row.type === 'remove' ? null : ++newLine
  }
  return { rows, coarse }
}

function appendChanges(rows, before, after) {
  for (const text of before) rows.push({ type: 'remove', text })
  for (const text of after) rows.push({ type: 'add', text })
}

function appendLcs(rows, before, after) {
  const width = after.length + 1
  const lengths = new Uint32Array((before.length + 1) * width)
  for (let left = before.length - 1; left >= 0; left--) {
    for (let right = after.length - 1; right >= 0; right--) {
      const index = left * width + right
      lengths[index] = before[left] === after[right] ? 1 + lengths[index + width + 1]
        : Math.max(lengths[index + width], lengths[index + 1])
    }
  }

  let left = 0
  let right = 0
  while (left < before.length && right < after.length) {
    if (before[left] === after[right]) {
      rows.push({ type: 'same', text: before[left] })
      left++
      right++
    } else if (lengths[(left + 1) * width + right] >= lengths[left * width + right + 1]) {
      // 多个最长公共子序列时，固定先删除旧行，保证重复行的对比可复现。
      rows.push({ type: 'remove', text: before[left++] })
    } else {
      rows.push({ type: 'add', text: after[right++] })
    }
  }
  appendChanges(rows, before.slice(left), after.slice(right))
}
