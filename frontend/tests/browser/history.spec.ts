import { expect, test, type Page } from '@playwright/test'

const now = '2026-10-21T00:00:00Z'
const message = (id: number, conversationId = 1) => ({
  id, conversationId, sequence: id, role: id % 2 ? 'user' : 'assistant', status: 'completed', createdAt: now,
  content: `历史消息 ${id}\n${'这是一段用于验证历史分页和阅读位置的内容。\n'.repeat(5)}`,
})

async function openHistory(page: Page, options: { paused?: boolean; overlap?: boolean; failOnce?: boolean; duplicate?: boolean } = {}) {
  const all = Array.from({ length: 60 }, (_, index) => message(index + 1))
  const cursors: number[] = []
  const waiters: Array<() => void> = []
  let paused = options.paused ?? false
  let failures = options.failOnce ? 1 : 0
  let settled = 0
  function resume() { paused = false; waiters.splice(0).forEach(resolve => resolve()) }
  page.on('close', resume)
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (url.pathname === '/api/conversations') return route.fulfill({ json: [
      { id: 1, title: '自动历史分页', createdAt: now, updatedAt: now },
      { id: 2, title: '另一段历史', createdAt: now, updatedAt: now },
    ] })
    if (url.pathname === '/api/conversations/2/messages') return route.fulfill({ json: [message(101, 2), message(102, 2)] })
    if (url.pathname !== '/api/conversations/1/messages') return route.fulfill({ status: 404, json: { message: '未模拟的接口' } })
    const cursor = url.searchParams.get('beforeSequence')
    if (!cursor) return route.fulfill({ json: all.slice(-20) })
    const before = Number(cursor)
    cursors.push(before)
    try {
      if (paused) await new Promise<void>(resolve => waiters.push(resolve))
      if (failures > 0) { failures--; return await route.fulfill({ status: 503, json: { message: '历史暂时不可用' } }) }
      let history = all.filter(item => item.sequence < before).slice(-20)
      if (options.duplicate) history = all.slice(-20)
      else if (options.overlap && history.length === 20) history = [...history.slice(1), all.find(item => item.sequence === before)!]
      await route.fulfill({ json: history })
    } catch { /* 切换会话后请求可能已经被浏览器取消。 */ }
    finally { settled++ }
  })
  await page.goto('/')
  if ((page.viewportSize()?.width ?? 1280) < 761) await page.getByRole('button', { name: '打开导航' }).click()
  await page.getByRole('button', { name: '自动历史分页', exact: true }).click()
  await expect(page.locator('.message')).toHaveCount(20)
  await expect(page.getByLabel('输入消息')).toBeEnabled()
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollTop)).toBeGreaterThan(160)
  return { cursors, resume, settled: () => settled }
}

async function nearTop(page: Page, top = 0) {
  await page.locator('.chat-viewport').evaluate((node, top) => { node.scrollTop = top; node.dispatchEvent(new Event('scroll')) }, top)
}

for (const width of [1280, 390]) {
  test(`接近顶部自动连续加载历史，首屏不自动拉全量，到头后停止（${width}px）`, async ({ page }) => {
    await page.setViewportSize({ width, height: 844 })
    const fixture = await openHistory(page)
    expect(fixture.cursors).toEqual([])
    await nearTop(page, 100)
    await expect(page.locator('.message')).toHaveCount(40)
    expect(fixture.cursors).toEqual([41])
    await nearTop(page)
    await expect(page.locator('.message')).toHaveCount(60)
    expect(fixture.cursors).toEqual([41, 21])
    await nearTop(page)
    await expect(page.getByText('已到最早消息', { exact: true })).toBeVisible()
    for (let index = 0; index < 3; index++) await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -200 })
    expect(fixture.cursors).toEqual([41, 21, 1])
    await expect(page.locator('.message')).toHaveCount(60)
  })
}

test('分页期间不重复请求，去重并保留用户继续滚动后的阅读位置', async ({ page }) => {
  const fixture = await openHistory(page, { paused: true, overlap: true })
  await nearTop(page, 120)
  await expect.poll(() => fixture.cursors.length).toBe(1)
  await nearTop(page, 20)
  const anchor = page.locator('.message').filter({ hasText: '历史消息 41' })
  const before = (await anchor.boundingBox())!.y
  for (let index = 0; index < 5; index++) await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -100 })
  expect(fixture.cursors).toEqual([41])
  fixture.resume()
  await expect(page.locator('.message')).toHaveCount(39)
  await expect(page.getByRole('button', { name: '加载更早的消息', exact: true })).toBeEnabled()
  expect(Math.abs((await anchor.boundingBox())!.y - before)).toBeLessThan(2)
  await expect(anchor).toHaveCount(1)
  expect(fixture.cursors).toEqual([41])
})

test('历史请求失败保留现有内容，再次上滑可以重试', async ({ page }) => {
  const fixture = await openHistory(page, { failOnce: true })
  await nearTop(page)
  await expect(page.locator('.toast.error')).toHaveText('历史暂时不可用')
  await expect(page.locator('.message')).toHaveCount(20)
  await expect(page.getByRole('button', { name: '加载更早的消息', exact: true })).toBeEnabled()
  expect(fixture.cursors).toEqual([41])
  await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -200 })
  await expect(page.locator('.message')).toHaveCount(40)
  expect(fixture.cursors).toEqual([41, 41])
})

test('切换会话会取消旧分页，迟到响应不串消息、不修改新会话位置', async ({ page }) => {
  const fixture = await openHistory(page, { paused: true })
  await nearTop(page)
  await expect.poll(() => fixture.cursors.length).toBe(1)
  await page.getByRole('button', { name: '另一段历史', exact: true }).click()
  await expect(page.locator('.message')).toHaveCount(2)
  const top = await page.locator('.chat-viewport').evaluate(node => node.scrollTop)
  fixture.resume()
  await expect.poll(fixture.settled).toBe(1)
  await expect(page.locator('.message')).toHaveCount(2)
  await expect(page.locator('.chat-viewport')).toHaveJSProperty('scrollTop', top)
  await expect(page.getByText('历史消息 41', { exact: false })).toHaveCount(0)
  await page.getByRole('button', { name: '自动历史分页', exact: true }).click()
  await expect(page.locator('.message')).toHaveCount(20)
  await nearTop(page)
  await expect(page.locator('.message')).toHaveCount(40)
  expect(fixture.cursors).toEqual([41, 41])
})

test('重复整页不推进游标时停止自动翻页，避免反复拉相同消息', async ({ page }) => {
  const fixture = await openHistory(page, { duplicate: true })
  await nearTop(page)
  await expect(page.getByRole('button', { name: '加载更早的消息', exact: true })).toHaveCount(0)
  for (let index = 0; index < 3; index++) await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -100 })
  await expect(page.locator('.message')).toHaveCount(20)
  expect(fixture.cursors).toEqual([41])
})
