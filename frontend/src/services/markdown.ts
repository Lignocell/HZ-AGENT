import MarkdownIt, { type RendererRule } from 'markdown-it'

// 不接受模型提供的原始 HTML，也不启用会插入任意 HTML 的插件。
const markdown = new MarkdownIt({ html: false, breaks: true, linkify: false, typographer: false })
const caret = '<span class="typing-caret" aria-hidden="true"></span>'
const escape = markdown.utils.escapeHtml
const defaultValidateLink = markdown.validateLink.bind(markdown)
markdown.validateLink = url => defaultValidateLink(url) && /^(https?:|mailto:|#)/i.test(url)

const defaultLinkOpen = markdown.renderer.rules.link_open
markdown.renderer.rules.link_open = (tokens, index, options, env, renderer) => {
  if (!String(tokens[index].attrGet('href')).startsWith('#')) {
    tokens[index].attrSet('target', '_blank')
    tokens[index].attrSet('rel', 'noopener noreferrer')
    tokens[index].attrSet('referrerpolicy', 'no-referrer')
  }
  return defaultLinkOpen ? defaultLinkOpen(tokens, index, options, env, renderer) : renderer.renderToken(tokens, index, options)
}

// 图片链接不自动请求外部地址，避免模型输出导致隐私泄漏或跟踪请求。
markdown.renderer.rules.image = (tokens, index) => `<span class="markdown-image-placeholder">[图片：${escape(tokens[index].content || '未命名')}，未自动加载]</span>`
markdown.renderer.rules.table_open = () => '<div class="markdown-table-scroll"><table>\n'
markdown.renderer.rules.table_close = () => '</table></div>\n'

const renderCode: RendererRule = (tokens, index) => {
  const token = tokens[index]
  const language = markdown.utils.unescapeAll(token.info).trim().split(/\s+/)[0].slice(0, 40) || '代码'
  return `<div class="code-block"><span class="code-language">${escape(language)}</span><pre><code>${escape(token.content)}${token.meta?.showCaret ? caret : ''}</code></pre></div>\n`
}
markdown.renderer.rules.fence = renderCode
markdown.renderer.rules.code_block = renderCode
markdown.renderer.rules.typing_caret = () => caret

export function renderMarkdown(content: string, showCaret = false): string {
  const tokens = markdown.parse(content, {})
  let attached = false
  if (showCaret) {
    // 把光标插入最后一段文字/列表项/表格单元格或代码中，而不是另起一行。
    for (let index = tokens.length - 1; index >= 0; index--) {
      const token = tokens[index]
      if (token.type === 'inline') {
        token.children ||= []
        token.children.push(new MarkdownIt.Token('typing_caret', 'span', 0))
        attached = true
        break
      }
      if (token.type === 'fence' || token.type === 'code_block') {
        token.meta = { ...token.meta, showCaret: true }
        attached = true
        break
      }
      if (token.type === 'hr') break
    }
  }
  return markdown.renderer.render(tokens, markdown.options, {}) + (showCaret && !attached ? caret : '')
}
