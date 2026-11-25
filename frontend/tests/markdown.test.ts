import assert from 'node:assert/strict'
import { test } from 'node:test'
import { renderMarkdown, renderMarkdownBlocks } from '../src/services/markdown.ts'
import { highlightCode } from '../src/services/codeHighlight.ts'

test('渲染标题、粗体、列表、引用、表格、行内代码和删除线', () => {
  const html = renderMarkdown('# 会议记录\n\n**重点**与`requestId`，~~旧方案~~\n\n- 事项一\n- 事项二\n\n1. 第一步\n2. 第二步\n\n> 引用\n\n| 负责人 | 任务 |\n| --- | --- |\n| 小何 | 测试 |')
  for (const expected of ['<h1>会议记录</h1>', '<strong>重点</strong>', '<code>requestId</code>', '<s>旧方案</s>', '<ul>', '<ol>', '<blockquote>', '<th>负责人</th>', '<td>测试</td>', 'markdown-table-scroll']) assert.ok(html.includes(expected), expected)
})

test('代码块包括未闭合围栏都按文字转义，不执行 HTML', () => {
  const html = renderMarkdown('```html\n<script>alert(1)</script>\n<img src=x onerror=alert(2)>')
  assert.ok(html.includes('code-language">html'))
  assert.ok(html.includes('&lt;script&gt;alert(1)&lt;/script&gt;'))
  assert.ok(html.includes('&lt;img src=x onerror=alert(2)&gt;'))
  assert.doesNotMatch(html, /<(?:script|img)\b/i)
})

test('围栏代码和缩进代码各自提供复制按钮，行内代码不提供', () => {
  const html = renderMarkdown('`行内代码`\n\n```java\nint count = 1;\n```\n\n    print("hello")\n')
  assert.equal((html.match(/data-copy-code/g) || []).length, 2)
  assert.equal((html.match(/class="code-toolbar"/g) || []).length, 2)
  assert.match(html, /type="button" class="code-copy" data-copy-code aria-label="复制代码"/)
  assert.match(html, /<code>int count = 1;\n<\/code>/)
  assert.equal(renderMarkdown('`只有行内代码`').includes('data-copy-code'), false)
})

test('复制按钮只包含复制和成功图标，不显示中文文字', () => {
  const html = renderMarkdown('```java\nint count = 1;\n```')
  const content = html.match(/<button[^>]*data-copy-code[^>]*>([\s\S]*?)<\/button>/)?.[1]
  assert.ok(content)
  assert.match(content, /class="code-copy-symbol"/)
  assert.match(content, /class="code-copied-symbol"/)
  assert.doesNotMatch(content, /复制|已复制/)
  assert.match(html, /title="Copy code"/)
})

test('代码块语言标签保持转义，复制按钮不把代码嵌入 HTML 属性', () => {
  const html = renderMarkdown('```"><img\n<button onclick="alert(1)">正文</button>\n```')
  assert.match(html, /code-language">&quot;&gt;&lt;img<\/span>/)
  assert.match(html, /&lt;button onclick=&quot;alert\(1\)&quot;&gt;正文&lt;\/button&gt;/)
  assert.doesNotMatch(html, /<(?:img|script)\b/i)
  assert.doesNotMatch(html, /<button[^>]*\bonclick=/i)
})

test('原始 HTML 不启用，图片不自动加载外部资源', () => {
  const html = renderMarkdown('<img src="https://tracker.example/pixel" onerror="alert(1)">\n\n![会议图片](https://tracker.example/image.png)\n\n<script>alert(2)</script>')
  assert.doesNotMatch(html, /<(?:script|img|iframe)\b/i)
  assert.ok(html.includes('&lt;img'))
  assert.ok(html.includes('会议图片，未自动加载'))
})

test('限制链接协议，安全外链隔离新窗口', () => {
  for (const url of ['javascript:alert(1)', 'vbscript:alert(1)', 'data:text/html,hello', 'file:///C:/secret', '/api/conversations', '//tracker.example']) {
    assert.doesNotMatch(renderMarkdown(`[危险链接](${url})`), /<a\b/, url)
  }
  const html = renderMarkdown('[文档](https://example.com "说明") 和 [邮件](mailto:test@example.com)')
  assert.match(html, /href="https:\/\/example.com"/)
  assert.match(html, /target="_blank"/)
  assert.match(html, /rel="noopener noreferrer"/)
  assert.match(html, /referrerpolicy="no-referrer"/)
  assert.match(html, /href="mailto:test@example.com"/)
})

test('光标插入最后一个段落、列表项、表格单元格或代码中', () => {
  assert.match(renderMarkdown('正文', true), /正文<span class="typing-caret"[^>]*><\/span><\/p>/)
  assert.match(renderMarkdown('- 列表', true), /列表<span class="typing-caret"[^>]*><\/span><\/li>/)
  assert.match(renderMarkdown('| 列 |\n| --- |\n| 值 |', true), /值<span class="typing-caret"[^>]*><\/span><\/td>/)
  assert.match(renderMarkdown('```java\n代码', true), /代码<span class="typing-caret"[^>]*><\/span><\/code>/)
  assert.doesNotMatch(renderMarkdown('正文'), /typing-caret/)
})

test('逐字到达的 Markdown 前缀都能解析，HTML 片段不变成可执行标签', () => {
  const content = '# 标题\n\n**重点** [文档](https://example.com)\n\n```html\n<img src=x onerror=alert(1)>\n```'
  let prefix = ''
  for (const character of content) {
    prefix += character
    const html = renderMarkdown(prefix, true)
    assert.doesNotMatch(html, /<(?:img|script|iframe)\b/i)
  }
})

test('按块渲染保持已完成段落稳定，且末尾块正确携带光标', () => {
  const before = renderMarkdownBlocks('# 标题\n\n第一段正文。\n\n第二段', true)
  const after = renderMarkdownBlocks('# 标题\n\n第一段正文。\n\n第二段继续输入', true)
  assert.equal(before.length, 3)
  assert.equal(after.length, 3)
  assert.equal(before[0], after[0])
  assert.equal(before[1], after[1])
  assert.notEqual(before[2], after[2])
  assert.match(after[2], /第二段继续输入<span class="typing-caret"[^>]*><\/span><\/p>/)
})

test('代码高亮保留原文字符且严格转义 HTML/脚本内容', () => {
  const htmlCode = '<iframe src="https://tracker.example/frame" onclick=alert(1)></iframe>'
  const highlightedHtml = highlightCode(htmlCode, 'html')
  assert.doesNotMatch(highlightedHtml, /<(?:iframe|script|img)\b/i)
  assert.ok(highlightedHtml.includes('class="hl-tag"'))
  assert.ok(highlightedHtml.includes('&lt;'))
  assert.ok(highlightedHtml.includes('&gt;'))

  const javaCode = 'String title = "**原样**"; // 注释\nint n = 42;'
  const highlightedJava = highlightCode(javaCode, 'java')
  assert.ok(highlightedJava.includes('hl-type'))
  assert.ok(highlightedJava.includes('hl-string'))
  assert.ok(highlightedJava.includes('hl-comment'))
  assert.ok(highlightedJava.includes('hl-number'))
  const stripped = highlightedJava.replace(/<[^>]+>/g, '').replace(/&quot;/g, '"').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&').replace(/&#39;/g, "'")
  assert.equal(stripped, javaCode)
})
