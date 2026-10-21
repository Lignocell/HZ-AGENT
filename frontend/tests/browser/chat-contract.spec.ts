import { expect, test, type Page } from '@playwright/test'

const now = '2026-10-20T10:00:00Z'
const conversation = { id: 1, title: 'Controller 联调', createdAt: now, updatedAt: now }
const sse = (event: string, data: unknown) => `event:${event}\ndata:${JSON.stringify(data)}\n\n`

async function openConversation(page: Page) {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/conversations') return route.fulfill({ json: [conversation] })
    if (path === '/api/conversations/1/messages') return route.fulfill({ json: [] })
    return route.fulfill({ status: 404, json: { message: '没有此接口' } })
  })
  await page.goto('/')
  await page.getByRole('button', { name: conversation.title, exact: true }).click()
  await expect(page.getByLabel('输入消息')).toBeEnabled()
}

test('按 Controller 格式发送 UUID、读取三个事件及统计，刷新后从历史恢复', async ({ page }) => {
  await openConversation(page)
  let history: object[] = []
  let generations = 0
  const unwantedRequests: string[] = []
  page.on('request', request => {
    if (request.url().includes('/api/chat/stream') || request.url().endsWith('/cancel')) unwantedRequests.push(request.url())
  })
  await page.route('**/api/conversations/1/messages?*', route => route.fulfill({ json: history }))
  await page.route('**/api/conversations/1/messages/stream', route => {
    generations++
    const request = route.request()
    const body = request.postDataJSON()
    expect(body).toEqual({ requestId: expect.stringMatching(/^[0-9a-f-]{36}$/), message: '用一句话介绍自己' })
    expect(request.headers()['accept']).toBe('text/event-stream')
    expect(request.headers()['content-type']).toBe('application/json')
    history = [
      { id: 10, conversationId: 1, sequence: 1, role: 'user', content: body.message, status: 'completed', createdAt: now, completedAt: now },
      { id: 11, conversationId: 1, sequence: 2, role: 'assistant', content: '我是你的本地助手。', status: 'completed', model: 'test-model', errorCode: null, createdAt: now, completedAt: now },
    ]
    return route.fulfill({ contentType: 'text/event-stream;charset=UTF-8', body:
      sse('accepted', { requestId: body.requestId, userMessageId: 10, assistantMessageId: 11 })
      + sse('delta', { requestId: body.requestId, content: '我是你的' })
      + sse('delta', { requestId: body.requestId, content: '本地助手。' })
      + sse('done', { requestId: body.requestId, status: 'completed', stats: { inputTokens: 10, outputTokens: 8, finishReason: 'stop' } }),
    })
  })
  await page.getByLabel('输入消息').fill('用一句话介绍自己')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('我是你的本地助手。', { exact: true })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '详情', exact: true }).click()
  await expect(page.getByText('10 / 8', { exact: true })).toBeVisible()
  await expect(page.getByText('stop', { exact: true })).toBeVisible()
  await page.reload()
  await page.getByRole('button', { name: conversation.title, exact: true }).click()
  await expect(page.getByText('用一句话介绍自己', { exact: true })).toHaveCount(1)
  await expect(page.getByText('我是你的本地助手。', { exact: true })).toHaveCount(1)
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  expect(generations).toBe(1)
  expect(unwantedRequests).toEqual([])
})

test('404 业务错误不被替换成接口未接入，详情保留错误码', async ({ page }) => {
  await openConversation(page)
  await page.route('**/api/conversations/1/messages/stream', route => route.fulfill({ status: 404, json: {
    requestId: route.request().postDataJSON().requestId, code: 'NOT_FOUND', message: '该会话已被删除', saved: false,
  } }))
  await page.getByLabel('输入消息').fill('不存在的会话')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('该会话已被删除', { exact: true })).toBeVisible()
  await expect(page.getByText('会话生成地址不可用', { exact: false })).toHaveCount(0)
  await expect(page.getByText('未保存', { exact: true })).toBeVisible()
  await expect(page.getByLabel('输入消息')).toHaveValue('不存在的会话')
  await page.getByRole('button', { name: '详情', exact: true }).click()
  await expect(page.getByText('NOT_FOUND', { exact: true })).toBeVisible()
})

for (const saved of [true, false, null]) {
  test(`HTTP 错误的 saved=${saved} 控制保存提示，不仅按状态码推断`, async ({ page }) => {
    await openConversation(page)
    // null 配合 409，验证明确的“未知”不会被状态码覆盖为“未保存”。
    await page.route('**/api/conversations/1/messages/stream', route => route.fulfill({ status: saved === null ? 409 : 503, json: {
      requestId: route.request().postDataJSON().requestId, code: 'GENERATION_FAILED', message: '本次生成失败', saved,
    } }))
    await page.getByLabel('输入消息').fill('保存状态测试')
    await page.getByRole('button', { name: '发送消息', exact: true }).click()
    await expect(page.getByText('本次生成失败', { exact: true })).toBeVisible()
    await expect(page.getByText('生成失败', { exact: true })).toBeVisible()
    await expect(page.getByText('未保存', { exact: true })).toHaveCount(saved === false ? 1 : 0)
    await expect(page.getByText('保存状态待确认', { exact: true })).toHaveCount(saved === null ? 1 : 0)
    await expect(page.getByLabel('输入消息')).toHaveValue(saved === false ? '保存状态测试' : '')
    await page.getByRole('button', { name: '详情', exact: true }).click()
    await expect(page.getByText('GENERATION_FAILED', { exact: true })).toBeVisible()
    await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
  })
}

test('SSE 保存失败且 saved=null 时保留部分文字和未知状态，不显示完成', async ({ page }) => {
  await openConversation(page)
  await page.route('**/api/conversations/1/messages/stream', route => {
    const { requestId } = route.request().postDataJSON()
    return route.fulfill({ contentType: 'text/event-stream', body:
      sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 })
      + sse('delta', { requestId, content: '需要保留的部分回复' })
      + sse('error', { requestId, code: 'PERSISTENCE_FAILED', message: '请刷新历史确认保存结果', saved: null }),
    })
  })
  await page.getByLabel('输入消息').fill('保存失败测试')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('需要保留的部分回复', { exact: true })).toBeVisible()
  await expect(page.getByText('请刷新历史确认保存结果', { exact: true })).toBeVisible()
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
})

test('取消接口未接入时只标记读取中断，不假装后端已取消', async ({ page }) => {
  await openConversation(page)
  await page.route('**/api/conversations/1/messages/stream', async route => {
    await new Promise(resolve => setTimeout(resolve, 1200))
    await route.fulfill({ contentType: 'text/event-stream', body: '' }).catch(() => {})
  })
  await page.getByLabel('输入消息').fill('停止测试')
  const started = page.waitForRequest('**/api/conversations/1/messages/stream')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await started
  await page.getByRole('button', { name: '停止生成', exact: true }).click()
  await expect(page.getByText('已中断', { exact: true })).toBeVisible()
  await expect(page.getByText('已停止接收，但取消请求未确认成功。请查询历史确认状态。', { exact: true })).toBeVisible()
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
  await expect(page.getByText('已取消', { exact: true })).toHaveCount(0)
})

test('200 但响应类型不对时拒绝按 SSE 读取，刷新历史仍能找回已保存回答', async ({ page }) => {
  await openConversation(page)
  let generated = false
  await page.route('**/api/conversations/1/messages?*', route => route.fulfill({ json: generated ? [
    { id: 10, sequence: 1, conversationId: 1, role: 'user', content: '响应头测试', status: 'completed', createdAt: now },
    { id: 11, sequence: 2, conversationId: 1, role: 'assistant', content: '后端已经保存的回答', status: 'completed', createdAt: now },
  ] : [] }))
  await page.route('**/api/conversations/1/messages/stream', route => {
    generated = true
    const { requestId } = route.request().postDataJSON()
    // 正文即使是 SSE，错误的响应类型仍然必须被识别，不能静默绕过协议检查。
    return route.fulfill({ status: 200, contentType: 'application/json', body:
      sse('accepted', { requestId, userMessageId: 10, assistantMessageId: 11 })
      + sse('delta', { requestId, content: '后端已经保存的回答' })
      + sse('done', { requestId, status: 'completed' }),
    })
  })
  await page.getByLabel('输入消息').fill('响应头测试')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByText('服务没有返回 SSE 流式响应。', { exact: true })).toBeVisible()
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
  await page.reload()
  await page.getByRole('button', { name: conversation.title, exact: true }).click()
  await expect(page.getByText('后端已经保存的回答', { exact: true })).toBeVisible()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await expect(page.getByText('保存状态待确认', { exact: true })).toHaveCount(0)
})
