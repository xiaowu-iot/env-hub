/**
 * 极简 Markdown 渲染（模型回答用）：标题、粗体、行内代码、代码块、列表、表格、段落。
 * 先整体转义 HTML 再加标签，模型输出里的任何 HTML 都不会被执行。
 */
function escape(text: string): string {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')
}

function inline(text: string): string {
  return text
    .replace(/`([^`]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/(^|[^*])\*([^*\s][^*]*)\*/g, '$1<em>$2</em>')
}

export function renderMarkdown(source: string | null | undefined): string {
  if (!source) return ''
  const lines = escape(source).split(/\r?\n/)
  const out: string[] = []
  let list: 'ul' | 'ol' | null = null
  let code = false
  let table: string[][] | null = null

  const closeList = () => {
    if (list) out.push(`</${list}>`)
    list = null
  }
  const flushTable = () => {
    if (!table) return
    const [head, ...body] = table.filter((r) => !r.every((c) => /^:?-{2,}:?$/.test(c.trim())))
    out.push(
      '<table><thead><tr>' +
        (head ?? []).map((c) => `<th>${inline(c.trim())}</th>`).join('') +
        '</tr></thead><tbody>',
    )
    body.forEach((r) => out.push('<tr>' + r.map((c) => `<td>${inline(c.trim())}</td>`).join('') + '</tr>'))
    out.push('</tbody></table>')
    table = null
  }

  for (const line of lines) {
    if (line.startsWith('```')) {
      closeList()
      flushTable()
      out.push(code ? '</code></pre>' : '<pre><code>')
      code = !code
      continue
    }
    if (code) {
      out.push(line + '\n')
      continue
    }
    if (/^\s*\|.*\|\s*$/.test(line)) {
      closeList()
      ;(table ??= []).push(line.trim().slice(1, -1).split('|'))
      continue
    }
    flushTable()
    const heading = /^(#{1,4})\s+(.*)$/.exec(line)
    const ul = /^\s*[-*]\s+(.*)$/.exec(line)
    const ol = /^\s*\d+[.、]\s+(.*)$/.exec(line) // i18n-ignore
    if (heading) {
      closeList()
      const level = Math.min(6, heading[1]!.length + 2)
      out.push(`<h${level}>${inline(heading[2]!)}</h${level}>`)
    } else if (ul || ol) {
      const kind = ul ? 'ul' : 'ol'
      if (list !== kind) {
        closeList()
        out.push(`<${kind}>`)
        list = kind
      }
      out.push(`<li>${inline((ul ?? ol)![1]!)}</li>`)
    } else if (!line.trim()) {
      closeList()
    } else {
      closeList()
      out.push(`<p>${inline(line)}</p>`)
    }
  }
  closeList()
  flushTable()
  if (code) out.push('</code></pre>')
  return out.join('')
}
