import { Marked } from 'marked'

const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }
function escape(value) {
  return value.replace(/[&<>"']/g, char => entities[char])
}

// HTML、原始块内的文本和图片说明均视为普通文字，绝不自动加载远程图片。
const markdown = new Marked({
  gfm: true,
  renderer: {
    html: token => escape(token.text),
    image: token => escape(token.text),
    text(token) {
      return token.tokens ? this.parser.parseInline(token.tokens) : escape(token.text)
    },
    code: token => '<pre><code>' + escape(token.text) + '</code></pre>\n',
    link({ href, title, tokens }) {
      const label = this.parser.parseInline(tokens)
      if (!/^(?:https?:\/\/|mailto:)/i.test(href) || /[\x00-\x1f\x7f]/.test(href) || !URL.canParse(href)) return label
      const hint = title ? ' title="' + escape(title) + '"' : ''
      return '<a rel="noopener noreferrer" target="_blank" href="' + escape(href) + '"' + hint + '>' + label + '</a>'
    },
  },
})

export function safeMarkdown(text) {
  try {
    return markdown.parse(text)
  } catch {
    // 极深嵌套等异常输入也不能绕过转义或阻断整条时间轴。
    return '<pre>' + escape(text) + '</pre>'
  }
}
