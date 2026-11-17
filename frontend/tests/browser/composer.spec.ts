import { expect, test, type Page } from '@playwright/test'

const now = '2026-10-21T00:00:00Z'
const sse = (event: string, data: unknown) => `event:${event}\ndata:${JSON.stringify(data)}\n\n`

async function openHistory(page: Page, options: { legacyAutoScroll?: boolean; enterToSend?: boolean } = {}) {
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await page.addInitScript(options => {
    localStorage.setItem('hz-agent.preferences', JSON.stringify({ autoScroll: options.legacyAutoScroll, enterToSend: options.enterToSend ?? true }))
  }, options)
  const history = Array.from({ length: 20 }, (_, index) => ({
    id: index + 1, conversationId: 1, sequence: index + 1,
    role: index % 2 ? 'assistant' : 'user', status: 'completed', createdAt: now,
    content: `历史消息 ${index + 1}\n${'这一段用于模拟正在上翻阅读的较长历史。\n'.repeat(8)}`,
  }))
  let requests = 0
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/conversations') return route.fulfill({ json: [{ id: 1, title: '发送定位测试', createdAt: now, updatedAt: now }] })
    if (path === '/api/conversations/1/messages') return route.fulfill({ json: history })
    if (path === '/api/conversations/1/messages/stream') {
      requests++
      const { requestId } = route.request().postDataJSON()
      return route.fulfill({ contentType: 'text/event-stream', body:
        sse('accepted', { requestId, userMessageId: 21, assistantMessageId: 22 })
        + sse('delta', { requestId, content: '这是新回复。\n'.repeat(100) })
        + sse('done', { requestId, status: 'completed', stats: { finishReason: 'stop' } }),
      })
    }
    return route.fulfill({ status: 404, json: { message: '未模拟的接口' } })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '发送定位测试', exact: true }).click()
  await expect(page.locator('.message')).toHaveCount(20)
  await expect(page.getByLabel('输入消息')).toBeEnabled()
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight)).toBeGreaterThan(1000)
  return () => requests
}

async function scrollUp(page: Page) {
  await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -600 })
  await page.locator('.chat-viewport').evaluate(node => { node.scrollTop = 0; node.dispatchEvent(new Event('scroll')) })
  await expect(page.getByRole('button', { name: '回到最新消息', exact: true })).toBeVisible()
}

for (const mode of ['enter', 'button'] as const) {
  test(`上翻阅读后通过 ${mode} 发送，会跳到最新消息`, async ({ page }) => {
    const count = await openHistory(page)
    await scrollUp(page)
    await page.getByLabel('输入消息').fill('现在发送一条新消息')
    await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
    if (mode === 'enter') await page.getByLabel('输入消息').press('Enter')
    else await page.getByRole('button', { name: '发送消息', exact: true }).click()
    await expect(page.getByText('现在发送一条新消息', { exact: true })).toBeVisible()
    await expect(page.locator('.message')).toHaveCount(22)
    await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
    expect(count()).toBe(1)
  })
}

test('只输入、Shift+Enter 换行或发送空消息，不打断上翻阅读', async ({ page }) => {
  const count = await openHistory(page)
  await scrollUp(page)
  const input = page.getByLabel('输入消息')
  await input.fill('第一行')
  await input.press('Shift+Enter')
  await expect(input).toHaveValue('第一行\n')
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
  await input.fill('   ')
  await input.press('Enter')
  await expect(page.locator('.message')).toHaveCount(20)
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
  expect(count()).toBe(0)
})

test('关闭 Enter 发送时，Enter 只换行，不发送也不跳底部', async ({ page }) => {
  const count = await openHistory(page, { enterToSend: false })
  await scrollUp(page)
  await page.getByLabel('输入消息').fill('只换行')
  await page.getByLabel('输入消息').press('Enter')
  await expect(page.getByLabel('输入消息')).toHaveValue('只换行\n')
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
  expect(count()).toBe(0)
})

test('旧自动滚动关闭偏好不再生效，主动发送后默认跟随回复', async ({ page }) => {
  await openHistory(page, { legacyAutoScroll: false })
  await scrollUp(page)
  await page.getByLabel('输入消息').fill('默认跟随的新消息')
  await page.getByLabel('输入消息').press('Enter')
  await expect(page.getByText('默认跟随的新消息', { exact: true })).toBeVisible()
  await expect(page.locator('.message')).toHaveCount(22)
  await expect(page.getByText('正在显示', { exact: true })).toHaveCount(0)
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
})

test('发送后再次上翻，后续动画不强行拉回底部', async ({ page }) => {
  await openHistory(page)
  await page.getByLabel('输入消息').fill('开始新一轮')
  await page.getByLabel('输入消息').press('Enter')
  await expect(page.getByText('正在显示', { exact: true })).toBeVisible()
  await scrollUp(page)
  await expect(page.locator('.message-assistant .markdown-content > p').last()).toHaveText('这是新回复。\n'.repeat(100))
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
})

async function pauseFrames(page: Page) {
  const now = Date.now()
  await page.clock.install({ time: new Date(now) })
  await page.clock.pauseAt(new Date(now + 1000))
}

test('发送后有快速下滑的中间帧，不被新消息或逐字刷新覆盖成瞬移', async ({ page }) => {
  await openHistory(page)
  await pauseFrames(page)
  await scrollUp(page)
  await page.getByLabel('输入消息').fill('观察快速下滑')
  await page.getByLabel('输入消息').press('Enter')
  await expect(page.locator('.message')).toHaveCount(22)
  await page.clock.runFor(80)
  const intermediate = await page.locator('.chat-viewport').evaluate(node => ({ top: node.scrollTop, bottom: node.scrollHeight - node.clientHeight }))
  expect(intermediate.top).toBeGreaterThan(0)
  expect(intermediate.top).toBeLessThan(intermediate.bottom - 10)
  await page.clock.runFor(160)
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
  await page.clock.runFor(1400)
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
})

test('回到最新消息按钮也使用快速下滑动画', async ({ page }) => {
  await openHistory(page)
  await pauseFrames(page)
  await scrollUp(page)
  await page.getByRole('button', { name: '回到最新消息', exact: true }).click()
  await page.clock.runFor(80)
  const intermediate = await page.locator('.chat-viewport').evaluate(node => ({ top: node.scrollTop, bottom: node.scrollHeight - node.clientHeight }))
  expect(intermediate.top).toBeGreaterThan(0)
  expect(intermediate.top).toBeLessThan(intermediate.bottom - 10)
  await page.clock.runFor(160)
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
})

test('快速下滑期间用户手动上翻，会停止动画，不再把页面拉回底部', async ({ page }) => {
  await openHistory(page)
  await pauseFrames(page)
  await scrollUp(page)
  await page.getByRole('button', { name: '回到最新消息', exact: true }).click()
  await page.clock.runFor(60)
  await scrollUp(page)
  await page.clock.runFor(400)
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', 0)
})

test('系统减少动态效果开启时，不播放滚动动画', async ({ page }) => {
  await openHistory(page)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await pauseFrames(page)
  await scrollUp(page)
  await page.getByRole('button', { name: '回到最新消息', exact: true }).click()
  // 时钟暂停且未推进任何动画帧，仍应立即到达底部。
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
})
