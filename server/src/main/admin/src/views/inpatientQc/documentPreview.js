// PHIS supplies plain text. Keep offsets in that string, including CRLF, tabs and punctuation.
const admission = '主诉 现病史 既往史 过敏史 个人史 婚育史 月经史 家族史 体格检查 专科检查 专科情况 辅助检查 初步诊断 修正诊断 补充诊断'
const course = '病例特点 病例摘要 诊断依据 拟诊讨论 鉴别诊断 诊疗计划 病情变化 查体 病情分析 处理意见 查房意见 诊疗措施'
const discharge = '入院情况 入院诊断 诊疗经过 治疗经过 出院诊断 出院情况 出院医嘱 出院带药 随访计划 注意事项'
const signatures = new Set(['签名', '医师签名', '医生签名', '记录医师', '住院医师', '主治医师', '上级医师'])
const headings = [...(admission + ' ' + course + ' ' + discharge).split(' '), ...signatures]
  .map(label => [...label].join('[ 　]*')).join('|')
// Recognize standalone, bracketed and field/value headings, not a mention within a sentence.
const heading = new RegExp(
  '(^[ \\t　]*|[。！？\\t ]|(?=【))' +
  '(?:【(' + headings + ')】[：:]?|(' + headings + ')[ 　]*(?:[：:]|(?=\\t|$)))', 'gm'
)

export function excerptOffset(text, excerpt) {
  if (!excerpt?.trim()) return -1
  const start = text.indexOf(excerpt)
  if (start === -1 || text.indexOf(excerpt, start + 1) !== -1) return -1
  return start
}

export function documentSections(text) {
  const sections = []
  function add(start, label = '', bodyStart = start) {
    const previous = sections.at(-1)
    if (previous) previous.end = start
    sections.push({ start, label, bodyStart, end: text.length, signature: signatures.has(label) })
  }
  add(0)
  for (const match of text.matchAll(heading)) {
    const start = match.index + match[1].length
    const label = (match[2] || match[3]).replace(/[ 　]/g, '')
    add(start, label, match.index + match[0].length)
  }
  // Unstructured notes keep each original line. A named section may span multiple lines.
  const preface = sections.shift()
  const lines = []
  for (const line of text.slice(0, preface.end).matchAll(/[^\r\n]+/g)) {
    if (line[0].trim()) lines.push({ ...preface, start: line.index, bodyStart: line.index, end: line.index + line[0].length })
  }
  return lines.concat(sections)
}

export function documentProblems(text, documentId, issues, sections) {
  const ranges = []
  for (const issue of issues) {
    if (issue.ignored) continue
    for (const source of issue.evidence) {
      if (source.documentId !== documentId) continue
      const start = excerptOffset(text, source.evidence)
      if (start === -1) continue
      const end = start + source.evidence.length
      const section = sections.find(row => start >= row.start && end <= row.end)
      ranges.push({ start, end, source, label: section?.label })
    }
  }
  return ranges
}

export function overlaps(a, b) {
  return a.start < b.end && b.start < a.end
}

// Split each visible field at the selected excerpt, even when it crosses section boundaries.
export function fieldParts(text, start, end, selected) {
  const value = text.slice(start, end)
  const trimmed = value.trim()
  if (!trimmed) return []
  const from = start + value.indexOf(trimmed)
  const to = from + trimmed.length
  if (!selected || !overlaps({ start: from, end: to }, selected)) return [{ text: trimmed }]
  const a = Math.max(from, selected.start)
  const b = Math.min(to, selected.end)
  return [{ text: text.slice(from, a) }, { text: text.slice(a, b), marked: true }, { text: text.slice(b, to) }]
    .filter(part => part.text)
}
