import { expect, test, type Page } from '@playwright/test'

declare global {
  interface Window {
    themeAudioProbe: { contexts: number; started: number; active: number }
    themeTestStream?: { emit: (event: string, data: Record<string, unknown>) => void; close: () => void }
  }
}

async function open(page: Page, settings = false) {
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  const requests: string[] = []
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    requests.push(path)
    if (path === '/api/conversations') return route.fulfill({ json: [] })
    if (path === '/api/settings/memory') return route.fulfill({ json: { autoExtraction: false } })
    return route.fulfill({ status: 404, json: { message: '接口尚未接入' } })
  })
  await page.goto(settings ? '/#settings' : '/')
  await expect(page.locator('.list-skeleton')).toHaveCount(0)
  if (settings) await expect(page.getByRole('switch', { name: '自动提取长期记忆' })).toBeEnabled()
  return requests
}

const reveal = (page: Page) => page.locator('.liquid-reveal')
const live = (page: Page, selector: string) => page.locator(`#app ${selector}`)

async function toggle(page: Page) { await live(page, '.theme-button').click() }

for (const width of [390, 768, 1440]) {
  test(`双向液体揭示、主题作用域、草稿与两层对齐（${width}px）`, async ({ page }) => {
    await page.setViewportSize({ width, height: 960 })
    // 固定动画时钟，截图不与真实的 1.9 秒结束时间赛跑。
    await page.clock.install({ time: new Date('2026-11-12T12:00:00Z') })
    await page.clock.pauseAt(new Date('2026-11-12T12:00:01Z'))
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    const requests = await open(page)
    await page.getByLabel('输入消息').fill('切换后继续写，不要丢掉这份草稿。')
    for (const theme of ['dark', 'light']) {
      await toggle(page)
      await expect(reveal(page)).toHaveAttribute('data-theme', theme)
      await expect(reveal(page)).toHaveAttribute('aria-hidden', 'true')
      await expect(reveal(page)).toHaveAttribute('inert', '')
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme === 'dark' ? 'light' : 'dark')
      expect(await reveal(page).evaluate(node => getComputedStyle(node).getPropertyValue('--page').trim())).toBe(theme === 'dark' ? '#191917' : '#f5f4ed')
      expect(await reveal(page).evaluate(node => getComputedStyle(node).getPropertyValue('--ambient-sage-opacity').trim())).toBe(theme === 'dark' ? '.09' : '.33')
      const original = (await live(page, '.composer').boundingBox())!
      const copy = (await reveal(page).locator('.composer').boundingBox())!
      expect(Math.abs(original.x - copy.x) + Math.abs(original.y - copy.y) + Math.abs(original.width - copy.width)).toBeLessThan(1)
      await expect(page.locator('#chat-input')).toHaveCount(1)
      await expect(reveal(page).locator('textarea')).toHaveValue('切换后继续写，不要丢掉这份草稿。')
      await page.clock.runFor(1200)
      expect(await page.evaluate(() => {
        const path = document.querySelector<SVGPathElement>('.liquid-definitions path')
        return path?.isPointInFill(new DOMPoint(30, innerHeight * 0.6)) && !path.isPointInFill(new DOMPoint(30, 10))
      })).toBe(true)
      // 默认隐藏 caret 会改写真实 textarea 的 style，从而按设计中断快照。
      await page.screenshot({ path: `artifacts/liquid-${theme}-${width}.png`, caret: 'initial' })
      await expect(reveal(page)).toBeAttached()
      await page.clock.runFor(800)
      await expect(reveal(page)).toHaveCount(0)
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await expect(page.getByLabel('输入消息')).toHaveValue('切换后继续写，不要丢掉这份草稿。')
    }
    expect(requests).toEqual(['/api/conversations'])
    expect(errors).toEqual([])
  })
}

test('设置页滚动位置、sticky 插画和移动端 fixed 侧栏保持对齐，不重复请求设置', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const requests = await open(page, true)
  await live(page, '.settings-workspace').evaluate(node => { node.scrollTop = 170 })
  await toggle(page)
  await expect(reveal(page)).toBeAttached()
  expect(await reveal(page).locator('.settings-workspace').evaluate(node => node.scrollTop)).toBe(170)
  for (const selector of ['.settings-aside', '.appearance-card']) {
    const original = (await live(page, selector).boundingBox())!
    const copy = (await reveal(page).locator(selector).boundingBox())!
    expect(Math.abs(original.x - copy.x) + Math.abs(original.y - copy.y)).toBeLessThan(1)
  }
  await expect(reveal(page)).toHaveCount(0)
  expect(requests.filter(path => path === '/api/settings/memory')).toHaveLength(1)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByRole('button', { name: '打开导航' }).click()
  await expect.poll(async () => (await live(page, '.sidebar').boundingBox())!.x).toBe(10)
  // 打开的导航遮罩本来就会阻止点击页头；程序触发仅用于检查 fixed 元素的快照对齐。
  await live(page, '.theme-button').evaluate((button: HTMLButtonElement) => button.click())
  await expect(reveal(page)).toBeAttached()
  const original = (await live(page, '.sidebar').boundingBox())!
  const copy = (await reveal(page).locator('.sidebar').boundingBox())!
  expect(Math.abs(original.x - copy.x) + Math.abs(original.y - copy.y)).toBeLessThan(1)
  await expect(reveal(page)).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('侧栏仍在滑动时直接切换，不创建位置错误的静态副本', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await open(page)
  await page.getByRole('button', { name: '打开导航' }).click()
  const moving = await page.evaluate(() => {
    // 在同一帧内启动一个真实的 CSS transform 过渡，避免依赖测试机器的点击速度。
    const sidebar = document.querySelector<HTMLElement>('#app .sidebar')!
    sidebar.style.transition = 'none'
    sidebar.style.transform = 'translateX(-280px)'
    void sidebar.offsetWidth
    sidebar.style.transition = 'transform 1s linear'
    sidebar.style.transform = 'translateX(0)'
    void sidebar.offsetWidth
    const moving = sidebar.getAnimations().some(animation => animation instanceof CSSTransition)
    const button = document.querySelector<HTMLButtonElement>('#app .theme-button')!
    button.click()
    return moving
  })
  expect(moving).toBe(true)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(reveal(page)).toHaveCount(0)
  await expect(live(page, '.sidebar')).toHaveClass(/is-open/)
})

test('PhotoShow 的 SVG 装饰类不会在首帧前取消动画，真正的样式变化仍会中断', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 911 })
  await probeAudio(page)
  await page.addInitScript(() => {
    new MutationObserver(() => {
      if (document.querySelector('.liquid-reveal')) {
        // 复现扩展在副本插入之后、动画首帧之前修改原始 SVG 的行为。
        document.querySelector('#app .theme-button svg')?.classList.add('photoshow__thumb--animate')
      }
    }).observe(document, { childList: true, subtree: true })
  })
  await open(page, true)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  await toggle(page)
  await expect(reveal(page)).toHaveAttribute('data-phase', 'fill')
  await live(page, '.theme-button svg').evaluate(node => node.classList.remove('photoshow__thumb--animate'))
  await expect(reveal(page)).toBeAttached()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(4)
  await toggle(page)
  await expect(reveal(page)).toBeAttached()
  // 同一批次既有扩展类又有非扩展类变化时，不能把整批记录都忽略。
  await live(page, '.theme-button svg').evaluate(node => node.classList.add('photoshow__thumb--animate', 'changed-icon'))
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
})

for (const action of ['repeat', 'resize', 'wheel', 'input', 'hidden', 'reduced', 'navigate', 'mutation']) {
  test(`动画中断后提交目标主题、清理临时层且不锁住交互：${action}`, async ({ page }) => {
    await open(page)
    await toggle(page)
    await expect(reveal(page)).toBeAttached()
    if (action === 'repeat') await toggle(page)
    if (action === 'resize') await page.setViewportSize({ width: 920, height: 740 })
    if (action === 'wheel') await page.mouse.wheel(0, 120)
    if (action === 'input') await page.getByLabel('输入消息').fill('动画中也可以继续输入。')
    if (action === 'hidden') await page.evaluate(() => { Object.defineProperty(document, 'hidden', { configurable: true, value: true }); document.dispatchEvent(new Event('visibilitychange')) })
    if (action === 'reduced') await page.emulateMedia({ reducedMotion: 'reduce' })
    if (action === 'navigate') await page.getByRole('button', { name: '关于你的记忆', exact: true }).click()
    if (action === 'mutation') await page.evaluate(() => { document.querySelector('#app .welcome-description')!.textContent = '页面内容更新了。' })
    await expect(reveal(page)).toHaveCount(0)
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    expect(await page.evaluate(() => JSON.parse(localStorage.getItem('hz-agent.preferences')!).theme)).toBe('dark')
    if (action === 'hidden') await page.evaluate(() => { delete (document as Partial<Document>).hidden; document.dispatchEvent(new Event('visibilitychange')) })
    await toggle(page)
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  })
}

test('减少动态效果和缺少 SVG 裁剪时直接切换；原生弹窗不被快照覆盖', async ({ page }) => {
  await open(page)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await toggle(page)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(reveal(page)).toHaveCount(0)
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await page.evaluate(() => {
    const supports = CSS.supports.bind(CSS)
    CSS.supports = ((property: string, value: string) => property === 'clip-path' ? false : supports(property, value)) as typeof CSS.supports
  })
  await toggle(page)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await expect(reveal(page)).toHaveCount(0)
  await page.reload()
  await expect(page.locator('.list-skeleton')).toHaveCount(0)
  await page.getByRole('button', { name: '开启一段新对话' }).click()
  await page.getByLabel('会话名称').fill('弹窗里的草稿')
  await live(page, '.theme-button').evaluate((button: HTMLButtonElement) => button.click())
  await expect(page.getByRole('dialog')).toBeVisible()
  await expect(page.getByLabel('会话名称')).toHaveValue('弹窗里的草稿')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(reveal(page)).toHaveCount(0)
})

test('首屏在 Vue 加载前就恢复夜读主题；禁用存储时仍可切换', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('hz-agent.preferences', JSON.stringify({ theme: 'dark' })))
  const entry = /\/src\/main\.ts(?:\?.*)?$/
  await page.route(entry, route => route.fulfill({ contentType: 'text/javascript', body: '' }))
  await page.goto('/')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  expect(await page.locator('html').evaluate(node => getComputedStyle(node).backgroundColor)).toBe('rgb(25, 25, 23)')
  await expect(page.locator('#app')).toBeEmpty()
  await page.unroute(entry)
  await page.addInitScript(() => { Storage.prototype.getItem = () => { throw new Error('Storage disabled') }; Storage.prototype.setItem = () => { throw new Error('Storage disabled') } })
  await open(page)
  await toggle(page)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
})

async function probeAudio(page: Page) {
  await page.addInitScript(() => {
    window.themeAudioProbe = { contexts: 0, started: 0, active: 0 }
    const Native = window.AudioContext
    window.AudioContext = class extends Native {
      constructor() { super(); window.themeAudioProbe.contexts++ }
      createOscillator() { return instrument(super.createOscillator()) }
      createBufferSource() { return instrument(super.createBufferSource()) }
    }
    function instrument<T extends AudioScheduledSourceNode>(node: T): T {
      const start = node.start.bind(node)
      const disconnect = node.disconnect.bind(node)
      let playing = false
      node.start = (...args: Parameters<typeof node.start>) => { playing = true; window.themeAudioProbe.started++; window.themeAudioProbe.active++; start(...args) }
      node.disconnect = () => { if (playing) { playing = false; window.themeAudioProbe.active-- }; disconnect() }
      return node
    }
  })
}

test('音效默认关闭、延迟初始化、试听和主题复用单一 AudioContext，静音/后台清理音源', async ({ page }) => {
  await probeAudio(page)
  await open(page, true)
  await expect(page.getByRole('switch', { name: '主题切换音效' })).toHaveAttribute('aria-checked', 'false')
  await expect(page.getByRole('button', { name: '试听水声' })).toBeDisabled()
  await toggle(page)
  await expect(reveal(page)).toHaveCount(0)
  expect(await page.evaluate(() => window.themeAudioProbe.contexts)).toBe(0)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  expect(await page.evaluate(() => window.themeAudioProbe.contexts)).toBe(0)
  await page.getByRole('slider', { name: '主题音效音量' }).evaluate((node: HTMLInputElement) => { node.value = '55'; node.dispatchEvent(new Event('input', { bubbles: true })) })
  await page.getByRole('button', { name: '试听水声' }).click()
  expect(await page.evaluate(() => window.themeAudioProbe.contexts)).toBe(1)
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(3)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  await toggle(page)
  await expect(reveal(page)).toHaveAttribute('data-phase', 'fill')
  expect(await page.evaluate(() => window.themeAudioProbe.contexts)).toBe(1)
  const started = await page.evaluate(() => window.themeAudioProbe.started)
  expect(started).toBe(6)
  await toggle(page)
  await expect(reveal(page)).toHaveCount(0)
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(started)
  await page.getByRole('button', { name: '试听水声' }).click()
  await page.evaluate(() => { Object.defineProperty(document, 'hidden', { configurable: true, value: true }); document.dispatchEvent(new Event('visibilitychange')) })
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  await page.reload()
  await expect(page.getByRole('switch', { name: '主题切换音效' })).toHaveAttribute('aria-checked', 'true')
  await expect(page.getByRole('slider', { name: '主题音效音量' })).toHaveValue('55')
  expect(await page.evaluate(() => window.themeAudioProbe.contexts)).toBe(0)
  await page.getByRole('button', { name: '试听水声' }).click()
  await page.getByRole('slider', { name: '主题音效音量' }).evaluate((node: HTMLInputElement) => { node.value = '0'; node.dispatchEvent(new Event('input', { bubbles: true })) })
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  await expect(page.getByRole('button', { name: '试听水声' })).toBeDisabled()
})

test('没有音频 API 时主题仍正常完成，试听给出可见提示', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(() => { Object.defineProperty(window, 'AudioContext', { configurable: true, value: undefined }) })
  await open(page, true)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  await page.getByRole('button', { name: '试听水声' }).click()
  await expect(page.getByText('当前浏览器暂时无法播放音效，请检查声音权限。')).toBeVisible()
  await toggle(page)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  expect(errors).toEqual([])
})

test('正常完成只播一次收尾，减少动态效果只播短反馈；卸载时停止并清理动画和音源', async ({ page }) => {
  await probeAudio(page)
  await open(page, true)
  await page.getByRole('switch', { name: '主题切换音效' }).click()
  await toggle(page)
  await expect(reveal(page)).toHaveCount(0)
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(4)
  await expect.poll(() => page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await toggle(page)
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(5)
  await expect(reveal(page)).toHaveCount(0)
  await expect.poll(() => page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await toggle(page)
  await expect(reveal(page)).toHaveAttribute('data-phase', 'fill')
  await page.evaluate(() => {
    const root = document.querySelector('#app') as HTMLElement & { __vue_app__: { unmount: () => void } }
    root.__vue_app__.unmount()
  })
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('#app')).toBeEmpty()
  expect(await page.evaluate(() => window.themeAudioProbe.active)).toBe(0)
  expect(await page.evaluate(() => window.themeAudioProbe.started)).toBe(8)
})

test('流式生成期间直接切换，SSE 继续接收且不额外发送生成或取消请求', async ({ page }) => {
  await page.addInitScript(() => {
    const fetch = window.fetch.bind(window)
    window.fetch = async (input, options) => {
      const url = input instanceof Request ? input.url : String(input)
      if (new URL(url, location.href).pathname !== '/api/chat/stream') return fetch(input, options)
      const encoder = new TextEncoder()
      return new Response(new ReadableStream({ start(controller) {
        window.themeTestStream = {
          emit: (event, data) => controller.enqueue(encoder.encode(`event:${event}\ndata:${JSON.stringify(data)}\n\n`)),
          close: () => controller.close(),
        }
      } }), { headers: { 'Content-Type': 'text/event-stream' } })
    }
  })
  const requests = await open(page)
  await page.getByLabel('输入消息').fill('继续生成，不要被主题打断。')
  await page.getByRole('button', { name: '发送消息', exact: true }).click()
  await expect(page.getByRole('button', { name: '停止生成' })).toBeVisible()
  await toggle(page)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(reveal(page)).toHaveCount(0)
  await page.evaluate(() => { window.themeTestStream!.emit('delta', { content: '主题切换后仍在接收。' }); window.themeTestStream!.emit('done', {}); window.themeTestStream!.close() })
  await expect(page.locator('.message-assistant .markdown-content')).toHaveText('主题切换后仍在接收。')
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  expect(requests).toEqual(['/api/conversations'])
})

test('设置页切换主题直接生效不触发流动特效，右上角按钮保留流动特效', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await open(page, true)
  await page.locator('.theme-option[data-theme-choice="dark"]').click()
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.locator('.theme-option[data-theme-choice="light"]').click()
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await toggle(page)
  await expect(reveal(page)).toBeAttached()
  await expect(reveal(page)).toHaveAttribute('data-theme', 'dark')
  await expect(reveal(page)).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
})
