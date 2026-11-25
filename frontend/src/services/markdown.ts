import MarkdownIt, { type RendererRule } from 'markdown-it'
import { highlightCode } from './codeHighlight.ts'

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

const renderCode: RendererRule = (tokens, index, _options, env) => {
  const token = tokens[index]
  const rawLanguage = markdown.utils.unescapeAll(token.info).trim().split(/\s+/)[0].slice(0, 40)
  const language = rawLanguage || '代码'
  const useHighlight = Boolean((env as { highlight?: boolean } | undefined)?.highlight)
  const body = useHighlight ? highlightCode(token.content, rawLanguage) : escape(token.content)
  return `<div class="code-block"><div class="code-toolbar"><span class="code-language">${escape(language)}</span><button type="button" class="code-copy" data-copy-code aria-label="复制代码" title="Copy code"><svg class="code-copy-symbol" aria-hidden="true" viewBox="0 0 24 24"><rect x="8" y="8" width="12" height="13" rx="2"/><path d="M16 8V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h3"/></svg><svg class="code-copied-symbol" aria-hidden="true" viewBox="0 0 24 24"><path d="m5 12 4 4L19 6"/></svg></button></div><pre><code>${body}${token.meta?.showCaret ? caret : ''}</code></pre></div>\n`
}
markdown.renderer.rules.fence = renderCode
markdown.renderer.rules.code_block = renderCode
markdown.renderer.rules.typing_caret = () => caret

function parseWithCaret(content: string, showCaret: boolean) {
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
  return { tokens, attached }
}

export function renderMarkdown(content: string, showCaret = false): string {
  const { tokens, attached } = parseWithCaret(content, showCaret)
  return markdown.renderer.render(tokens, markdown.options, {}) + (showCaret && !attached ? caret : '')
}

/**
 * 按顶层块切分渲染结果，便于流式更新时只修补末尾变化块，保留前面段落与代码块的 DOM 状态与划词选区。
 */
export function renderMarkdownBlocks(content: string, showCaret = false, highlight = true): string[] {
  const { tokens, attached } = parseWithCaret(content, showCaret)
  const blocks: string[] = []
  let depth = 0
  let start = 0
  const env = { highlight }

  for (let index = 0; index < tokens.length; index++) {
    depth += tokens[index].nesting
    if (depth === 0) {
      const html = markdown.renderer.render(tokens.slice(start, index + 1), markdown.options, env).trim()
      if (html) blocks.push(html)
      start = index + 1
    }
  }
  if (start < tokens.length) {
    const tail = markdown.renderer.render(tokens.slice(start), markdown.options, env).trim()
    if (tail) blocks.push(tail)
  }
  if (showCaret && !attached) blocks.push(caret)
  return blocks
}
