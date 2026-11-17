import { expect, test, type Page } from '@playwright/test'

const now = '2026-11-17T00:00:00Z'
const conversation = (id: number) => ({ id, title: `批量测试 ${id}`, createdAt: now, updatedAt: now })

async function mockConversations(page: Page, count = 3, blocked = new Set<number>()) {
  let stored = Array.from({ length: count }, (_, index) => conversation(index + 1))
  const deleteRequests: number[] = []
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url())
    if (url.pathname === '/api/conversations') {
      const pageNumber = Number(url.searchParams.get('page') || 0)
      return route.fulfill({ json: stored.slice(pageNumber * 20, pageNumber * 20 + 20) })
    }
    if (/\/api\/conversations\/\d+\/messages$/.test(url.pathname)) return route.fulfill({ json: [] })
    if (route.request().method() === 'DELETE' && /\/api\/conversations\/\d+$/.test(url.pathname)) {
      const id = Number(url.pathname.split('/').at(-1))
      deleteRequests.push(id)
      if (blocked.has(id)) return route.fulfill({ status: 409, json: { message: '正在生成' } })
      stored = stored.filter(item => item.id !== id)
      return route.fulfill({ status: 204 })
    }
    return route.fulfill({ status: 404, json: { message: '未模拟的接口' } })
  })
  return { deleteRequests, remaining: () => stored }
}

test('记忆入口位于我的空间正上方', async ({ page }) => {
  await mockConversations(page)
  await page.goto('/')
  const memory = page.locator('.sidebar-bottom').getByRole('button', { name: '关于你的记忆', exact: true })
  await expect(memory).toBeVisible()
  expect(await memory.evaluate(button => button.parentElement?.nextElementSibling?.classList.contains('settings-link'))).toBe(true)
})

test('全选只删除已加载会话，不删除下一页，删除后回到临时对话', async ({ page }) => {
  const state = await mockConversations(page, 25)
  await page.goto('/')
  await page.getByRole('button', { name: '批量测试 1', exact: true }).click()
  await page.getByRole('button', { name: '批量删除会话' }).click()
  await expect(page.getByRole('checkbox', { name: /^选择会话：/ })).toHaveCount(20)
  await page.getByRole('checkbox', { name: '全选当前列表' }).check()
  await page.getByRole('button', { name: '删除所选', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading')).toHaveText('删除选中的 20 段对话？')
  expect(state.deleteRequests).toEqual([])
  await dialog.getByRole('button', { name: '确认批量删除', exact: true }).click()
  await expect(dialog).toHaveCount(0)
  expect(state.deleteRequests).toEqual(Array.from({ length: 20 }, (_, index) => index + 1))
  expect(state.remaining().map(item => item.id)).toEqual([21, 22, 23, 24, 25])
  await expect(page.locator('.breadcrumbs strong')).toHaveText('临时对话')
  await expect(page.locator('.conversation-item')).toHaveCount(5)
})

test('取消批量确认不发送任何删除请求', async ({ page }) => {
  const state = await mockConversations(page)
  await page.goto('/')
  await page.getByRole('button', { name: '批量删除会话' }).click()
  await page.getByRole('checkbox', { name: '全选当前列表' }).check()
  await page.getByRole('button', { name: '删除所选', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '取消', exact: true }).click()
  expect(state.deleteRequests).toEqual([])
  expect(state.remaining()).toHaveLength(3)
})

test('部分失败保留失败项，重试不会再次删除已成功的会话', async ({ page }) => {
  const blocked = new Set([2])
  const state = await mockConversations(page, 3, blocked)
  await page.goto('/')
  await page.getByRole('button', { name: '批量删除会话' }).click()
  await page.getByRole('checkbox', { name: '选择会话：批量测试 1', exact: true }).check()
  await page.getByRole('checkbox', { name: '选择会话：批量测试 2', exact: true }).check()
  await page.getByRole('button', { name: '删除所选', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '确认批量删除', exact: true }).click()
  await expect(dialog.getByRole('alert')).toContainText('1 段对话未删除')
  await expect(dialog.getByRole('alert')).toContainText('批量测试 2')
  expect(state.deleteRequests).toEqual([1, 2])
  expect(state.remaining().map(item => item.id)).toEqual([2, 3])
  blocked.delete(2)
  await dialog.getByRole('button', { name: '重试删除', exact: true }).click()
  await expect(dialog).toHaveCount(0)
  expect(state.deleteRequests).toEqual([1, 2, 2])
  expect(state.remaining().map(item => item.id)).toEqual([3])
})

test('正在生成的会话不可选，全选会跳过它', async ({ page }) => {
  const state = await mockConversations(page, 2)
  let release: () => void = () => {}
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/conversations/1/messages/stream', async route => {
    const { requestId } = route.request().postDataJSON()
    await pending
    const event = (name: string, data: unknown) => `event:${name}\ndata:${JSON.stringify(data)}\n\n`
    await route.fulfill({ contentType: 'text/event-stream', body:
      event('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 })
      + event('delta', { requestId, content: '完成测试' })
      + event('done', { requestId, status: 'completed' }),
    })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '批量测试 1', exact: true }).click()
  await page.getByLabel('输入消息').fill('生成中测试')
  const started = page.waitForRequest('**/api/conversations/1/messages/stream')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await started
  await page.getByRole('button', { name: '批量删除会话' }).click()
  await expect(page.getByRole('checkbox', { name: '选择会话：批量测试 1', exact: true })).toBeDisabled()
  await page.getByRole('checkbox', { name: '全选当前列表' }).check()
  await page.getByRole('button', { name: '删除所选', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '确认批量删除', exact: true }).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  expect(state.deleteRequests).toEqual([2])
  release()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
})
