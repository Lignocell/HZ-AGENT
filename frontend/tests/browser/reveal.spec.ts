import { expect, test, type Page } from '@playwright/test'

declare global {
  interface Window {
    revealTestStream?: {
      emit: (event: string, data: Record<string, unknown>) => void
      close: () => void
    }
  }
}

const now = '2026-10-21T00:00:00Z'
const conversations = [
  { id: 1, title: '逐字显示测试', createdAt: now, updatedAt: now },
  { id: 2, title: '另一段会话', createdAt: now, updatedAt: now },
]

async function open(page: Page, history: object[] = []) {
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await page.addInitScript(() => {
    const originalFetch = window.fetch.bind(window)
    // 用可控的浏览器流模拟一次真实分批到达，不启动服务端生成或写数据库。
    window.fetch = async (input, options) => {
      const url = input instanceof Request ? input.url : String(input)
      if (new URL(url, location.href).pathname !== '/api/conversations/1/messages/stream') return originalFetch(input, options)
      const { requestId } = JSON.parse(String(options?.body))
      const encoder = new TextEncoder()
      let closed = false
      let detach = () => {}
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          const abort = () => {
            if (!closed) { closed = true; controller.error(new DOMException('Aborted', 'AbortError')) }
            detach()
          }
          options?.signal?.addEventListener('abort', abort, { once: true })
          detach = () => options?.signal?.removeEventListener('abort', abort)
          window.revealTestStream = {
            emit(event, data) {
              if (!closed) controller.enqueue(encoder.encode(`event:${event}\ndata:${JSON.stringify({ requestId, ...data })}\n\n`))
            },
            close() { if (!closed) { closed = true; controller.close() }; detach() },
          }
          window.revealTestStream.emit('accepted', { userMessageId: 10, assistantMessageId: 11 })
        },
        cancel() { closed = true; detach() },
      })
      return new Response(stream, { headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } })
    }
  })
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/conversations') return route.fulfill({ json: conversations })
    if (path === '/api/conversations/1/messages') return route.fulfill({ json: history })
    if (path === '/api/conversations/2/messages') return route.fulfill({ json: [] })
    if (path.endsWith('/cancel')) return route.fulfill({ status: 204 })
    return route.fulfill({ status: 404, json: { message: '未模拟的接口' } })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '逐字显示测试', exact: true }).click()
  await expect(page.getByLabel('输入消息')).toBeEnabled()
}

async function send(page: Page) {
  await page.getByLabel('输入消息').fill('请整理会议记录')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.locator('.message-assistant .typing-dots')).toBeVisible()
}

async function delta(page: Page, content: string) {
  await page.evaluate(content => window.revealTestStream!.emit('delta', { content }), content)
}

async function done(page: Page) {
  await page.evaluate(() => {
    window.revealTestStream!.emit('done', { status: 'completed', stats: { inputTokens: 10, outputTokens: 20, finishReason: 'stop' } })
    window.revealTestStream!.close()
  })
}

test('一次收到约 200 字时逐字渐显，光标跟随正文，而不是整块跳出', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '会议确认了当前任务的分工与后续计划。'.repeat(12)
  await delta(page, content)
  const reply = page.locator('.message-assistant .markdown-content > p')
  await expect.poll(async () => (await reply.textContent())?.length || 0).toBeGreaterThan(0)
  const firstLength = (await reply.textContent())!.length
  expect(firstLength).toBeLessThan(content.length)
  await expect(page.locator('.markdown-content > p > .typing-caret')).toBeVisible()
  await expect.poll(async () => (await reply.textContent())?.length || 0).toBeGreaterThan(firstLength)
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
  await done(page)
  await expect(reply).toHaveText(content)
  await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
})

test('done 后快速追齐长回复，真实完成与耗时不等待动画，滚动跟随显示进度', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '会议记录：各负责人确认进度，下一次会议检查执行情况。\n'.repeat(40)
  await delta(page, content)
  await done(page)
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await expect(page.getByText('正在显示', { exact: true })).toBeVisible()
  const reply = page.locator('.message-assistant .markdown-content > p')
  expect((await reply.textContent())!.length).toBeLessThan(content.length)
  await page.getByRole('button', { name: '详情', exact: true }).click()
  const elapsed = page.locator('.message-details > div').filter({ hasText: '页面总耗时' }).locator('dd')
  const measured = await elapsed.textContent()
  await expect(reply).toHaveText(content, { timeout: 3000 })
  await expect(elapsed).toHaveText(measured!)
  await expect(page.getByText('10 / 20', { exact: true })).toBeVisible()
  await expect(page.getByText('正在显示', { exact: true })).toHaveCount(0)
  await expect.poll(() => page.locator('.chat-viewport').evaluate(node => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThan(4)
})

test('历史回复立即完整显示，不重新播放', async ({ page }) => {
  const content = '已经保存的会议记录。'.repeat(100)
  await open(page, [{ id: 11, sequence: 2, conversationId: 1, role: 'assistant', content, status: 'completed', createdAt: now }])
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await expect(page.getByText('正在显示', { exact: true })).toHaveCount(0)
  await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
})

test('切换会话不串字，返回时不重播缓存，后续新片段继续平滑显示', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '只属于原会话的记录。'.repeat(80)
  await delta(page, content)
  await expect.poll(async () => (await page.locator('.message-assistant .markdown-content > p').textContent())?.length || 0).toBeGreaterThan(0)
  await page.getByRole('button', { name: '另一段会话', exact: true }).click()
  await expect(page.locator('.message-assistant')).toHaveCount(0)
  await page.getByRole('button', { name: '逐字显示测试', exact: true }).click()
  const reply = page.locator('.message-assistant .markdown-content > p')
  await expect(reply).toHaveText(content)
  // 原回归只验证了缓存，没有验证返回后的新增片段，遗漏了动画被永久禁用的问题。
  for (let index = 0; index < 2; index++) {
    if (index > 0) {
      await page.getByRole('button', { name: '另一段会话', exact: true }).click()
      await page.getByRole('button', { name: '逐字显示测试', exact: true }).click()
    }
    const baseline = content + '切回后继续生成的新片段。'.repeat(30 * index)
    await expect(reply).toHaveText(baseline)
    const extra = '切回后继续生成的新片段。'.repeat(30)
    await delta(page, extra)
    await expect.poll(async () => (await reply.textContent())?.length || 0).toBeGreaterThan(baseline.length)
    expect((await reply.textContent())!.length).toBeLessThan(baseline.length + extra.length)
    await expect(page.locator('.markdown-content > p > .typing-caret')).toBeVisible()
  }
  await done(page)
  await expect(reply).toHaveText(content + '切回后继续生成的新片段。'.repeat(60))
})

test('在其他会话中结束的回复，切回时完整显示，不重新播放', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '离开后仍在原会话中生成的文字。'.repeat(60)
  await delta(page, content)
  await page.getByRole('button', { name: '另一段会话', exact: true }).click()
  await done(page)
  await expect(page.getByRole('button', { name: '返回生成中的对话' })).toHaveCount(0)
  await page.getByRole('button', { name: '逐字显示测试', exact: true }).click()
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await expect(page.getByText('正在显示', { exact: true })).toHaveCount(0)
  await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
})

test('达到输出上限时明确提示，保留已保存的正文，不误报生成失败', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '这是一段尚未写完的回答。'.repeat(20)
  await delta(page, content)
  await page.evaluate(() => {
    window.revealTestStream!.emit('done', { status: 'completed', stats: { outputTokens: 512, finishReason: 'length' } })
    window.revealTestStream!.close()
  })
  await expect(page.getByRole('status')).toContainText('已达到单次输出上限，内容可能未写完。')
  await expect(page.getByText('已结束', { exact: true })).toBeVisible()
  await expect(page.getByText('生成失败', { exact: true })).toHaveCount(0)
  await expect(page.getByText('保存状态待确认', { exact: true })).toHaveCount(0)
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await page.getByRole('button', { name: '另一段会话', exact: true }).click()
  await page.getByRole('button', { name: '逐字显示测试', exact: true }).click()
  await expect(page.getByRole('status')).toContainText('已达到单次输出上限')
})

test('正常结束不显示达到输出上限提示', async ({ page }) => {
  await open(page)
  await send(page)
  await delta(page, '这是一段完整的回答。')
  await done(page)
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await expect(page.getByText('已达到单次输出上限', { exact: false })).toHaveCount(0)
})

test('开启减少动态效果时直接显示，不强制逐字播放', async ({ page }) => {
  await open(page)
  await send(page)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const content = '遵循系统减少动态效果设置。'.repeat(40)
  await delta(page, content)
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await done(page)
  await expect(page.getByText('正在显示', { exact: true })).toHaveCount(0)
})

test('渐显按字素推进，不拆开 emoji 和组合音标', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '中👨‍👩‍👧‍👦e\u0301文🌱'.repeat(15)
  const prefixes = ['']
  for (const part of new Intl.Segmenter('zh', { granularity: 'grapheme' }).segment(content)) prefixes.push(prefixes.at(-1)! + part.segment)
  await delta(page, content)
  const reply = page.locator('.message-assistant .markdown-content > p')
  let previous = 0
  for (let index = 0; index < 4; index++) {
    await expect.poll(async () => {
      const visible = await reply.textContent() || ''
      expect(prefixes).toContain(visible)
      return visible.length
    }).toBeGreaterThan(previous)
    previous = (await reply.textContent())!.length
  }
  await done(page)
  await expect(reply).toHaveText(content)
})

test('生成失败立即展示全部已收到文字，不留下播放队列或覆盖错误提示', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '错误之前已经接收的文字。'.repeat(80)
  await delta(page, content)
  await expect.poll(async () => (await page.locator('.message-assistant .markdown-content > p').textContent())?.length || 0).toBeGreaterThan(0)
  await page.evaluate(() => window.revealTestStream!.emit('error', { code: 'GENERATION_FAILED', message: '上游生成失败', saved: true }))
  await expect(page.getByText('上游生成失败', { exact: true })).toBeVisible()
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
  await expect(page.getByText('已完成', { exact: true })).toHaveCount(0)
})

test('停止接收时结束动画，保留所有已收到文字，状态仍由真实请求决定', async ({ page }) => {
  await open(page)
  await send(page)
  const content = '停止前收到的文字。'.repeat(80)
  await delta(page, content)
  await expect.poll(async () => (await page.locator('.message-assistant .markdown-content > p').textContent())?.length || 0).toBeGreaterThan(0)
  await page.getByRole('button', { name: '停止生成', exact: true }).click()
  await expect(page.getByText('已中断', { exact: true })).toBeVisible()
  await expect(page.locator('.message-assistant .markdown-content > p')).toHaveText(content)
  await expect(page.locator('.message-assistant .typing-caret')).toHaveCount(0)
  await expect(page.getByText('保存状态待确认', { exact: true })).toBeVisible()
})

test('Markdown 与逐字显示同时工作，未闭合代码块也安全显示并保留末尾光标', async ({ page }) => {
  await open(page)
  await send(page)
  const code = 'System.out.println("会议记录");\n'.repeat(25)
  await delta(page, `## 会议记录\n\n- **决定**：明确下一步安排\n\n\`\`\`java\n${code}`)
  await expect(page.getByRole('heading', { name: '会议记录', exact: true })).toBeVisible()
  await expect(page.locator('.markdown-content li strong')).toHaveText('决定')
  await expect(page.locator('.code-block code > .typing-caret')).toBeVisible()
  await delta(page, '\n```\n\n记录结束。')
  await done(page)
  await expect(page.locator('.code-block code')).toHaveText(code)
  await expect(page.locator('.markdown-content > p').last()).toHaveText('记录结束。')
  await expect(page.locator('.markdown-content .typing-caret')).toHaveCount(0)
})

test('底部仍在逐字输出时加载更早历史，不把底部增长误算成顶部插入而跳动', async ({ page }) => {
  const history = Array.from({ length: 20 }, (_, index) => ({ id: index + 41, conversationId: 1, sequence: index + 41, role: 'assistant', content: `静态历史 ${index + 41}\n${'历史正文。\n'.repeat(8)}`, status: 'completed', createdAt: now }))
  await open(page, history)
  let release: () => void = () => {}
  const gate = new Promise<void>(resolve => { release = resolve })
  let requested = false
  await page.route('**/api/conversations/1/messages?*', async route => {
    requested = true
    await gate
    await route.fulfill({ json: history.map(item => ({ ...item, id: item.id - 20, sequence: item.sequence - 20, content: `更早历史 ${item.id - 20}\n${'更早的正文。\n'.repeat(8)}` })) })
  })
  await send(page)
  await delta(page, '底部仍在输出的内容。\n'.repeat(100))
  await page.locator('.chat-viewport').dispatchEvent('wheel', { deltaY: -1000 })
  await page.locator('.chat-viewport').evaluate(node => { node.scrollTop = 80; node.dispatchEvent(new Event('scroll')) })
  await expect.poll(() => requested).toBe(true)
  const anchor = page.locator('.message').filter({ hasText: '静态历史 41' })
  const before = (await anchor.boundingBox())!.y
  const currentReply = page.locator('.message-assistant .markdown-content > p').last()
  const length = (await currentReply.textContent())?.length || 0
  await expect.poll(async () => (await currentReply.textContent())?.length || 0).toBeGreaterThan(length)
  release()
  await expect(page.locator('.message')).toHaveCount(42)
  await expect(page.getByRole('button', { name: '加载更早的消息', exact: true })).toBeEnabled()
  expect(Math.abs((await anchor.boundingBox())!.y - before)).toBeLessThan(2)
  await done(page)
})
