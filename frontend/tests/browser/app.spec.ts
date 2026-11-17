import { expect, test, type Page } from '@playwright/test'
import type { Memory } from '../../src/types'

const now = '2026-10-13T10:00:00Z'
const conversations = [
  { id: 1, title: '学习与计划', createdAt: now, updatedAt: now },
  { id: 2, title: '生活里的小事', createdAt: now, updatedAt: now },
]
const message = (id: number, content: string, sequence = id) => ({ id, sequence, conversationId: 1, role: 'assistant', content, status: 'completed', createdAt: now })
const sse = (event: string, data: unknown) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`

async function mockBase(page: Page, online = true) {
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (online && path === '/api/conversations') return route.fulfill({ json: conversations })
    if (online && /\/conversations\/\d+\/messages$/.test(path)) return route.fulfill({ json: [] })
    await route.fulfill({ status: 404, json: { message: '接口尚未接入' } })
  })
}

test('桌面首页、离线说明与移动端导航没有横向溢出', async ({ page }) => {
  await mockBase(page, false)
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '今天，有什么想聊的？' })).toBeVisible()
  await expect(page.getByRole('button', { name: '对话空间', exact: true })).toHaveCount(0)
  await expect(page.getByText('会话列表暂时不可用')).toBeVisible()
  await page.screenshot({ path: 'artifacts/home-desktop.png', fullPage: true })
  await page.getByRole('button', { name: '理清一个想法' }).click()
  await expect(page.getByLabel('输入消息')).toHaveValue('我有一个想法，想请你帮我一起理清思路。')
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.getByRole('button', { name: '打开导航' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: 'artifacts/home-mobile.png', fullPage: true, animations: 'disabled' })
  await page.getByRole('button', { name: '打开导航' }).click()
  await page.getByRole('button', { name: '关于你的记忆' }).click()
  await expect(page.getByRole('heading', { name: '让重要的事，被记住。' })).toBeVisible()
  await expect(page.getByText('记忆接口尚未接入。', { exact: false })).toBeVisible()
  await page.screenshot({ path: 'artifacts/memories-mobile.png', fullPage: true, animations: 'disabled' })
})

test('流内报错保留部分回复，模型 HTML 只作为文字显示', async ({ page }) => {
  await mockBase(page)
  await page.route('**/api/chat/stream', route => route.fulfill({ contentType: 'text/event-stream', body: `data:${JSON.stringify('已经收到的文字 <img src=x onerror=alert(1)>')}\n\n${sse('error', '模型连接失败')}` }))
  await page.goto('/')
  await page.getByLabel('输入消息').fill('你好')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('已经收到的文字 <img src=x onerror=alert(1)>', { exact: true })).toBeVisible()
  await expect(page.getByText('模型连接失败', { exact: true })).toBeVisible()
  await expect(page.locator('.message-assistant img')).toHaveCount(0)
  await expect(page.getByText('生成失败', { exact: true })).toBeVisible()
})

test('缺少 done 的 EOF 不显示完成，也不覆盖回复', async ({ page }) => {
  await mockBase(page)
  await page.route('**/api/chat/stream', route => route.fulfill({ contentType: 'text/event-stream', body: 'data: "只有部分回复"\n\n' }))
  await page.goto('/')
  await page.getByLabel('输入消息').fill('你好')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('只有部分回复', { exact: true })).toBeVisible()
  await expect(page.getByText('连接已中断，但未收到完成事件。', { exact: false })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
})

test('生成中切换会话不会串消息，重新打开原会话可以看到终态', async ({ page }) => {
  await mockBase(page)
  let requestId = ''
  await page.route('**/api/conversations/1/messages/stream', async route => {
    requestId = route.request().postDataJSON().requestId
    await new Promise(resolve => setTimeout(resolve, 350))
    await route.fulfill({ contentType: 'text/event-stream', body: sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 }) + sse('delta', { requestId, content: '只属于第一段会话的回复' }) + sse('done', { requestId, status: 'completed', stats: { outputTokens: 12, memoryStatus: 'pending' } }) })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await expect(page.getByLabel('输入消息')).toBeEnabled()
  await page.getByLabel('输入消息').fill('第一段的问题')
  const started = page.waitForRequest('**/api/conversations/1/messages/stream')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await started
  await page.getByRole('button', { name: '生活里的小事', exact: true }).click()
  await expect(page.getByText('只属于第一段会话的回复', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '返回生成中的对话' })).toHaveCount(0, { timeout: 5000 })
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await expect(page.getByText('只属于第一段会话的回复', { exact: true })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '详情', exact: true }).click()
  await expect(page.getByText('记忆任务', { exact: true })).toHaveCount(0)
  await expect(page.getByText('等待处理', { exact: true })).toHaveCount(0)
  expect(requestId).toMatch(/^[0-9a-f-]{36}$/)
})

test('首片段前停止会发送带相同 UUID 的明确取消请求', async ({ page }) => {
  await mockBase(page)
  let requestId = ''
  let cancelId = ''
  await page.route('**/api/conversations/1/messages/stream', async route => {
    requestId = route.request().postDataJSON().requestId
    await new Promise(resolve => setTimeout(resolve, 1200))
    await route.fulfill({ contentType: 'text/event-stream', body: sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 }) + sse('done', { requestId, status: 'completed' }) }).catch(() => {})
  })
  await page.route('**/api/conversations/1/generations/*/cancel', route => { cancelId = new URL(route.request().url()).pathname.split('/').at(-2)!; return route.fulfill({ status: 204 }) })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await page.getByLabel('输入消息').fill('停止测试')
  const started = page.waitForRequest('**/api/conversations/1/messages/stream')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await started
  await page.getByRole('button', { name: '停止生成', exact: true }).click()
  await expect(page.getByText('已中断', { exact: true })).toBeVisible()
  await expect(page.getByText('已取消', { exact: true })).toHaveCount(0)
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
  expect(cancelId).toBe(requestId)
})

test('历史游标分页去重，新建、删除及未接入生成都走真实接口', async ({ page }) => {
  await mockBase(page)
  let cursor = ''
  let storedConversations = [...conversations]
  await page.route('**/api/conversations/1/messages?*', route => {
    cursor = new URL(route.request().url()).searchParams.get('beforeSequence') || ''
    return route.fulfill({ json: cursor ? [message(1, '更早的消息'), message(21, '最近的消息 21')] : Array.from({ length: 20 }, (_, i) => message(i + 21, `最近的消息 ${i + 21}`)) })
  })
  await page.route('**/api/conversations?*', route => route.fulfill({ json: storedConversations }))
  await page.route('**/api/conversations', route => {
    if (route.request().method() !== 'POST') return route.fallback()
    const created = { ...conversations[0], id: 3, title: route.request().postDataJSON().title }
    storedConversations.unshift(created)
    return route.fulfill({ status: 201, json: created })
  })
  await page.route('**/api/conversations/3', route => {
    storedConversations = storedConversations.filter(item => item.id !== 3)
    return route.fulfill({ status: 204 })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await page.locator('.chat-viewport').evaluate(node => { node.scrollTop = 0; node.dispatchEvent(new Event('scroll')) })
  await expect(page.getByText('更早的消息', { exact: true })).toBeAttached()
  await expect(page.getByText('最近的消息 21', { exact: true })).toHaveCount(1)
  expect(cursor).toBe('21')
  await page.getByRole('button', { name: '开启一段新对话' }).click()
  await page.getByLabel('会话名称').fill('新的测试会话')
  await page.getByRole('button', { name: '创建会话', exact: true }).click()
  await expect(page.getByRole('button', { name: '新的测试会话', exact: true })).toBeVisible()
  await page.getByLabel('输入消息').fill('不会回退到旧接口')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('会话生成地址不可用，请确认 Java 已重启且该会话仍然存在。', { exact: true })).toBeVisible()
  await expect(page.getByText('未保存', { exact: true })).toBeVisible()
  await expect(page.getByLabel('输入消息')).toHaveValue('不会回退到旧接口')
  await page.getByRole('button', { name: '删除会话：新的测试会话' }).click()
  await page.getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(page.getByRole('button', { name: '新的测试会话', exact: true })).toHaveCount(0)
})

test('删除后重新分页，不遗漏前移到第一页的会话', async ({ page }) => {
  await mockBase(page)
  let stored = Array.from({ length: 25 }, (_, index) => ({ id: 25 - index, title: `分页会话 ${25 - index}`, createdAt: now, updatedAt: now }))
  await page.route('**/api/conversations?*', route => {
    const pageNumber = Number(new URL(route.request().url()).searchParams.get('page'))
    return route.fulfill({ json: stored.slice(pageNumber * 20, pageNumber * 20 + 20) })
  })
  await page.route('**/api/conversations/25', route => {
    stored = stored.filter(item => item.id !== 25)
    return route.fulfill({ status: 204 })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '删除会话：分页会话 25', exact: true }).click()
  await page.getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(page.getByRole('button', { name: '分页会话 5', exact: true })).toBeAttached()
  await page.getByRole('button', { name: '加载更多对话' }).click()
  await expect(page.getByRole('button', { name: '分页会话 1', exact: true })).toBeAttached()
  await expect(page.locator('.conversation-item')).toHaveCount(24)
})

for (const width of [1280, 390]) {
  test(`删除冲突在弹窗内可见，成功通知位于导航栏下方（${width}px）`, async ({ page }) => {
    await page.setViewportSize({ width, height: 844 })
    await mockBase(page)
    let blocked = true
    let stored = [...conversations]
    await page.route('**/api/conversations?*', route => route.fulfill({ json: stored }))
    await page.route('**/api/conversations/2', route => {
      if (blocked) return route.fulfill({ status: 409, json: { error: 'Conflict' } })
      stored = stored.filter(item => item.id !== 2)
      return route.fulfill({ status: 204 })
    })
    await page.goto('/')
    if (width < 761) await page.getByRole('button', { name: '打开导航' }).click()
    await page.getByRole('button', { name: '删除会话：生活里的小事', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByRole('button', { name: '确认删除', exact: true }).click()
    await expect(dialog.getByRole('alert')).toHaveText('这段会话正在生成回复，请先停止生成后再删除。')
    await expect(dialog.getByRole('alert')).toBeVisible()
    await expect(page.locator('.toast.error')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '生活里的小事', exact: true })).toBeAttached()
    blocked = false
    await dialog.getByRole('button', { name: '确认删除', exact: true }).click()
    await expect(dialog).toHaveCount(0)
    await expect(page.getByRole('button', { name: '生活里的小事', exact: true })).toHaveCount(0)
    const toast = page.locator('.toast.success')
    await expect(toast).toHaveText('会话已删除。')
    const topbar = (await page.locator('.topbar').boundingBox())!
    await expect.poll(async () => (await toast.boundingBox())!.y).toBeGreaterThanOrEqual(topbar.y + topbar.height)
    const bounds = (await toast.boundingBox())!
    expect(bounds.y).toBeLessThan(topbar.y + topbar.height + 30)
    expect(Math.abs(bounds.x + bounds.width / 2 - (topbar.x + topbar.width / 2))).toBeLessThan(2)
  })
}

test('请求失败不会覆盖等待期间编辑的新草稿', async ({ page }) => {
  await mockBase(page)
  await page.route('**/api/conversations/1/messages/stream', async route => {
    await new Promise(resolve => setTimeout(resolve, 350))
    await route.fulfill({ status: 404, json: { message: '接口尚未接入' } })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await expect(page.getByLabel('输入消息')).toBeEnabled()
  await page.getByLabel('输入消息').fill('第一条问题')
  const started = page.waitForRequest('**/api/conversations/1/messages/stream')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await started
  await page.getByLabel('输入消息').fill('等待时写下的新草稿')
  await expect(page.getByText('未保存', { exact: true })).toBeVisible()
  await expect(page.getByLabel('输入消息')).toHaveValue('等待时写下的新草稿')
})

test('正式流缺少终态时提交取消，保留部分文字和未知保存状态', async ({ page }) => {
  await mockBase(page)
  let requestId = ''
  let cancelId = ''
  await page.route('**/api/conversations/1/messages/stream', route => {
    requestId = route.request().postDataJSON().requestId
    return route.fulfill({ contentType: 'text/event-stream', body: sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 }) + sse('delta', { requestId, content: '需要保留的部分文字' }) })
  })
  await page.route('**/api/conversations/1/generations/*/cancel', route => {
    cancelId = new URL(route.request().url()).pathname.split('/').at(-2)!
    return route.fulfill({ status: 204 })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await expect(page.getByLabel('输入消息')).toBeEnabled()
  await page.getByLabel('输入消息').fill('中断测试')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('需要保留的部分文字', { exact: true })).toBeVisible()
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
  await expect.poll(() => cancelId).toBe(requestId)
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
})

test('浏览器偏好跨刷新保留，未接入抽取开关不会显示成功', async ({ page }) => {
  await mockBase(page)
  await page.goto('/#settings')
  await expect(page.getByRole('switch', { name: '自动提取长期记忆' })).toBeDisabled()
  await expect(page.getByRole('switch', { name: '跟随最新回复' })).toHaveCount(0)
  await page.getByRole('switch', { name: 'Enter 发送消息' }).click()
  await page.reload()
  await expect(page.getByRole('switch', { name: 'Enter 发送消息' })).toHaveAttribute('aria-checked', 'false')
  await page.screenshot({ path: 'artifacts/settings-desktop.png', fullPage: true })
})

test('保存失败保留文字，刷新历史后以服务端保存终态为准', async ({ page }) => {
  await mockBase(page)
  let generated = false
  await page.route('**/api/conversations/1/messages?*', route => route.fulfill({ json: generated ? [message(11, '需要保留的回复')] : [] }))
  await page.route('**/api/conversations/1/messages/stream', route => {
    const requestId = route.request().postDataJSON().requestId
    generated = true
    return route.fulfill({ contentType: 'text/event-stream', body: sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 }) + sse('delta', { requestId, content: '需要保留的回复' }) + sse('error', { requestId, code: 'PERSISTENCE_FAILED', message: '回复保存失败', saved: false }) })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '学习与计划', exact: true }).click()
  await page.getByLabel('输入消息').fill('保存失败测试')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('需要保留的回复', { exact: true })).toBeVisible()
  await expect(page.getByText('未保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '刷新当前会话历史' }).click()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await expect(page.getByText('未保存', { exact: true })).toHaveCount(0)
  await expect(page.getByText('需要保留的回复', { exact: true })).toHaveCount(1)
})

test('记忆保留新增、来源、历史和软删除，不提供编辑与候选确认', async ({ page }) => {
  await mockBase(page)
  let stored: Memory[] = [{ id: 1, type: 'profile', memoryKey: 'profile.name', memoryValue: '小何', content: '姓名：小何', origin: 'extracted', status: 'active', version: 1, sourceMessageId: 8, evidence: '你可以叫我小何', createdAt: now, updatedAt: now }, { id: 2, type: 'preference', memoryKey: 'preference.beverage', memoryValue: '喜欢咖啡', content: '喜欢咖啡', origin: 'extracted', status: 'superseded', version: 2, sourceMessageId: 9, evidence: '我喜欢咖啡', createdAt: now, updatedAt: now }]
  const sourceRequests: number[] = []
  await page.route(/\/api\/memories\/\d+\/source$/, route => {
    const id = Number(new URL(route.request().url()).pathname.split('/').at(-2))
    sourceRequests.push(id)
    return id === 1
      ? route.fulfill({ json: conversations[0] })
      : route.fulfill({ status: 404, json: { detail: '来源对话不可用' } })
  })
  await page.route('**/api/memories', route => {
    if (route.request().method() !== 'POST') return route.fulfill({ json: stored })
    const input = route.request().postDataJSON()
    const created: Memory = { ...input, id: 3, origin: 'manual', status: 'active', version: 1, sourceMessageId: null, evidence: null, createdAt: now, updatedAt: now }
    stored.push(created)
    return route.fulfill({ status: 201, json: created })
  })
  await page.route(/\/api\/memories\/\d+$/, route => {
    expect(route.request().method()).toBe('DELETE')
    const id = Number(new URL(route.request().url()).pathname.split('/').at(-1))
    stored = stored.map(item => item.id === id ? { ...item, status: 'deleted', version: item.version + 1 } : item)
    return route.fulfill({ status: 204 })
  })
  await page.goto('/#memories')
  await expect(page.getByRole('button', { name: '编辑记忆' })).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '等待确认' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认保留' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '最近的后台活动', exact: false })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '来自对话' })).toBeVisible()
  expect(sourceRequests).toEqual([])
  await page.getByRole('button', { name: '来自对话' }).click()
  await expect(page.getByText('你可以叫我小何', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '打开来源对话：学习与计划', exact: true }).click()
  await expect(page.locator('.breadcrumbs strong')).toHaveText('学习与计划')
  await page.getByRole('button', { name: '关于你的记忆', exact: true }).click()
  await page.getByRole('tab', { name: '变更历史' }).click()
  await expect(page.getByText('喜欢咖啡', { exact: true })).toBeVisible()
  await expect(page.getByText('已被替代', { exact: true })).toBeVisible()
  await page.getByRole('tab', { name: '当前记忆' }).click()
  await page.getByRole('button', { name: '添加一条记忆' }).click()
  await page.getByRole('dialog').getByLabel('记忆类型').selectOption('event')
  await page.getByLabel('经历或目标').fill('计划完成HZ-AGENT核心版本')
  await page.getByRole('button', { name: '保存记忆', exact: true }).click()
  await expect(page.getByText('计划完成HZ-AGENT核心版本', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '手动记录', exact: true }).click()
  await expect(page.getByText('手动录入，不属于某个对话', { exact: true })).toBeVisible()
  expect(sourceRequests).toEqual([1])
  await page.getByRole('button', { name: '知道了' }).click()
  await page.locator('.memory-card').filter({ hasText: '计划完成HZ-AGENT核心版本' }).getByRole('button', { name: '删除记忆', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '删除记忆', exact: true }).click()
  await expect(page.getByText('计划完成HZ-AGENT核心版本', { exact: true })).toHaveCount(0)
  await page.getByRole('tab', { name: '变更历史' }).click()
  await expect(page.getByText('计划完成HZ-AGENT核心版本', { exact: true })).toBeVisible()
  await expect(page.getByText('已删除', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '来自对话' }).click()
  await expect(page.getByText('来源对话已删除或不可用', { exact: true })).toBeVisible()
  expect(sourceRequests).toEqual([1, 2])
  await expect(page.getByRole('dialog').getByText('#9', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '知道了' }).click()
  await page.screenshot({ path: 'artifacts/memories-desktop.png', fullPage: true })
})

test('来源会话不在侧栏已加载列表中，仍能打开并显示真实标题', async ({ page }) => {
  await mockBase(page)
  const source = { ...conversations[0], id: 99, title: '较早的来源对话' }
  await page.route('**/api/memories', route => route.fulfill({ json: [
    { id: 27, type: 'profile', memoryKey: 'profile.name', memoryValue: '小何', content: '姓名：小何', origin: 'extracted', status: 'active', version: 1, sourceMessageId: 230, evidence: '你可以叫我小何', createdAt: now, updatedAt: now },
  ] }))
  await page.route('**/api/memories/27/source', route => route.fulfill({ json: source }))
  await page.goto('/#memories')
  await page.getByRole('button', { name: '来自对话', exact: true }).click()
  await page.getByRole('button', { name: '打开来源对话：较早的来源对话', exact: true }).click()
  await expect(page.locator('.breadcrumbs strong')).toHaveText('较早的来源对话')
  await expect(page.getByLabel('输入消息')).toBeEnabled()
})

test('记忆页加载、刷新和等待期间不请求后台任务接口', async ({ page }) => {
  await mockBase(page)
  await page.clock.install()
  const taskRequests: string[] = []
  page.on('request', request => {
    if (new URL(request.url()).pathname === '/api/memories/tasks') taskRequests.push(request.url())
  })
  await page.route('**/api/memories', route => route.fulfill({ json: [] }))
  await page.goto('/#memories')
  await expect(page.getByRole('heading', { name: '从一件值得记住的小事开始' })).toBeVisible()
  const refreshed = page.waitForResponse('**/api/memories')
  await page.getByRole('button', { name: '刷新记忆', exact: true }).click()
  await refreshed
  await page.clock.fastForward(6000)
  expect(taskRequests).toEqual([])
})

test('自动抽取开关以服务端设置为准，修改后刷新仍保持', async ({ page }) => {
  await mockBase(page)
  let autoExtraction = true
  const updates: boolean[] = []
  await page.route('**/api/settings/memory', route => {
    if (route.request().method() === 'PATCH') {
      autoExtraction = route.request().postDataJSON().autoExtraction
      updates.push(autoExtraction)
    }
    return route.fulfill({ json: { autoExtraction } })
  })
  await page.goto('/#settings')
  const toggle = page.getByRole('switch', { name: '自动提取长期记忆' })
  await expect(toggle).toBeEnabled()
  await expect(toggle).toHaveAttribute('aria-checked', 'true')
  await toggle.click()
  await expect(toggle).toHaveAttribute('aria-checked', 'false')
  expect(updates).toEqual([false])
  await page.reload()
  await expect(toggle).toBeEnabled()
  await expect(toggle).toHaveAttribute('aria-checked', 'false')
})
