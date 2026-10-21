import { expect, test, type Page } from '@playwright/test'

const now = '2026-10-21T00:00:00Z'
const markdown = [
  '# 会议记录',
  '',
  '## 讨论结论',
  '',
  '**重要决定**：先完成当前链路，保留 `requestId`。',
  '',
  '- 检查保存结果',
  '- 补充异常测试',
  '',
  '1. 开发',
  '2. 验证',
  '',
  '> 下次会议检查执行情况。',
  '',
  '| 负责人 | 任务 | 日期 | 状态 |',
  '| --- | --- | --- | --- |',
  '| 小何 | 完成流式接口与消息持久化 | 10 月 21 日 | 进行中 |',
  '',
  '```java',
  'String title = "**代码里的符号保持原样**";',
  `System.out.println("${'长代码内容'.repeat(35)}");`,
  '```',
  '',
  '[参考资料](https://example.com/docs)',
].join('\n')

async function openHistory(page: Page, content: string, width = 1280) {
  await page.setViewportSize({ width, height: 844 })
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/conversations') return route.fulfill({ json: [{ id: 1, title: 'Markdown 测试', createdAt: now, updatedAt: now }] })
    if (path === '/api/conversations/1/messages') return route.fulfill({ json: [
      { id: 10, conversationId: 1, sequence: 1, role: 'user', content: '## 用户输入\n**保留原文**', status: 'completed', createdAt: now },
      { id: 11, conversationId: 1, sequence: 2, role: 'assistant', content, status: 'completed', createdAt: now },
    ] })
    return route.fulfill({ status: 404, json: { message: '未模拟的接口' } })
  })
  await page.goto('/')
  if (width < 761) await page.getByRole('button', { name: '打开导航' }).click()
  await page.getByRole('button', { name: 'Markdown 测试', exact: true }).click()
}

for (const width of [1280, 390]) {
  test(`Markdown 标题、列表、表格、代码及链接正确渲染，无页面横向溢出（${width}px）`, async ({ page }) => {
    await openHistory(page, markdown, width)
    const reply = page.locator('.message-assistant .markdown-content')
    await expect(reply.getByRole('heading', { name: '会议记录', level: 1 })).toBeVisible()
    await expect(reply.getByRole('heading', { name: '讨论结论', level: 2 })).toBeVisible()
    await expect(reply.locator('strong')).toHaveText('重要决定')
    await expect(reply.locator('ul > li')).toHaveCount(2)
    await expect(reply.locator('ol > li')).toHaveCount(2)
    await expect(reply.locator('blockquote')).toContainText('下次会议检查执行情况。')
    await expect(reply.getByRole('table')).toBeVisible()
    await expect(reply.getByRole('cell', { name: '小何', exact: true })).toBeVisible()
    await expect(reply.locator('.code-language')).toHaveText('java')
    await expect(reply.locator('.code-block code')).toContainText('**代码里的符号保持原样**')
    const link = reply.getByRole('link', { name: '参考资料', exact: true })
    await expect(link).toHaveAttribute('href', 'https://example.com/docs')
    await expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    await expect(page.locator('.message-user .message-content')).toHaveText('## 用户输入\n**保留原文**')
    await expect(page.locator('.message-user h2, .message-user strong')).toHaveCount(0)
    await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: `artifacts/markdown-${width}.png`, fullPage: true, animations: 'disabled' })
  })
}

test('模型 HTML 和危险链接不执行，图片不触发外部请求', async ({ page }) => {
  const outgoing: string[] = []
  const dialogs: string[] = []
  await page.route('https://tracker.example/**', route => { outgoing.push(route.request().url()); return route.abort() })
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss() })
  const content = [
    '<img src="https://tracker.example/pixel" onerror="alert(1)">',
    '',
    '<script>window.markdownXss = true</script>',
    '',
    '[危险链接](javascript:alert(2))',
    '',
    '![会议图片](https://tracker.example/image.png)',
    '',
    '```html',
    '<iframe src="https://tracker.example/frame"></iframe>',
    '```',
  ].join('\n')
  await openHistory(page, content)
  const reply = page.locator('.message-assistant .markdown-content')
  await expect(reply).toContainText('<img src="https://tracker.example/pixel" onerror="alert(1)">')
  await expect(reply).toContainText('会议图片，未自动加载')
  await expect(reply.locator('img, script, iframe, svg')).toHaveCount(0)
  await expect(reply.getByRole('link', { name: '危险链接' })).toHaveCount(0)
  expect(await page.evaluate(() => 'markdownXss' in window)).toBe(false)
  expect(outgoing).toEqual([])
  expect(dialogs).toEqual([])
})
