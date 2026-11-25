import { onScopeDispose, watch, type Ref } from 'vue'
import type { Theme } from './usePreferences'
import { LIQUID_IMPACT, liquidPath } from '../services/liquidGeometry'
import type { ThemeSound } from '../services/themeSound'

interface ThemeRevealOptions {
  getTheme: () => Theme
  onThemeChange: (theme: Theme) => void
  shouldSkip: () => boolean
  duration?: number
  sound?: ThemeSound
}

const SVG = 'http://www.w3.org/2000/svg'
let sequence = 0

function affectsSnapshot(record: MutationRecord) {
  if (record.type !== 'attributes' || record.attributeName !== 'class' || !(record.target instanceof Element)) return true
  // PhotoShow 会在悬停/点击 SVG 时增删装饰类，不应据此认定聊天或布局发生变化。
  // 仅排除这个已确认的扩展命名空间，其他 class、正文和属性变化仍会中断快照。
  const contentClasses = (value: string) => value.split(/\s+/).filter(name => name && !name.startsWith('photoshow__')).sort().join(' ')
  return contentClasses(record.oldValue || '') !== contentClasses(record.target.getAttribute('class') || '')
}

/** 只克隆 DOM，不创建第二个 Vue 实例，不执行组件生命周期或业务事件。 */
function snapshot(source: HTMLElement, theme: Theme) {
  const host = document.createElement('div')
  host.className = 'liquid-reveal'
  host.dataset.theme = theme
  host.dataset.phase = 'pour'
  host.setAttribute('aria-hidden', 'true')
  host.inert = true

  const definitions = document.createElementNS(SVG, 'svg')
  definitions.classList.add('liquid-definitions')
  const clip = document.createElementNS(SVG, 'clipPath')
  clip.id = `hz-liquid-${++sequence}`
  clip.setAttribute('clipPathUnits', 'userSpaceOnUse')
  const path = document.createElementNS(SVG, 'path')
  clip.append(path)
  definitions.append(clip)

  const layer = document.createElement('div')
  layer.className = 'liquid-reveal-layer'
  layer.style.clipPath = `url(#${clip.id})`
  const clone = source.cloneNode(true) as HTMLElement
  const originals = [source, ...source.querySelectorAll('*')]
  const copies = [clone, ...clone.querySelectorAll('*')]
  const pairs = new Map(originals.map((node, index) => [node, copies[index]!]))
  const scrolls: { node: Element; top: number; left: number }[] = []
  const bounds = source.getBoundingClientRect()
  Object.assign(clone.style, { position: 'absolute', left: `${bounds.left}px`, top: `${bounds.top}px`, width: `${bounds.width}px`, height: `${bounds.height}px` })

  originals.forEach((original, index) => {
    const copy = copies[index]!
    copy.removeAttribute('id')
    copy.removeAttribute('autofocus')
    copy.removeAttribute('for')
    copy.removeAttribute('aria-labelledby')
    copy.removeAttribute('aria-describedby')
    copy.removeAttribute('aria-live')
    if (original instanceof HTMLInputElement && copy instanceof HTMLInputElement) { copy.value = original.value; copy.checked = original.checked }
    if (original instanceof HTMLTextAreaElement && copy instanceof HTMLTextAreaElement) copy.value = original.value
    if (original instanceof HTMLSelectElement && copy instanceof HTMLSelectElement) copy.selectedIndex = original.selectedIndex
    if (original.scrollTop || original.scrollLeft) scrolls.push({ node: copy, top: original.scrollTop, left: original.scrollLeft })
  })
  clone.querySelectorAll<HTMLElement>('[data-theme-choice]').forEach(button => {
    const selected = button.dataset.themeChoice === theme
    button.classList.toggle('active', selected)
    button.setAttribute('aria-pressed', String(selected))
  })

  layer.append(clone)
  host.append(definitions, layer)
  const paused: Animation[] = []
  const remove = () => { host.remove(); paused.forEach(animation => animation.play()) }
  try {
    document.body.append(host)
    scrolls.forEach(({ node, top, left }) => { node.scrollTop = top; node.scrollLeft = left })
    // 两层共享背景动画的当前相位，并在过渡期间暂停，避免玻璃背景重影。
    for (const animation of source.getAnimations({ subtree: true })) {
      const target = (animation.effect as KeyframeEffect | null)?.target
      const copy = target instanceof Element ? pairs.get(target) : undefined
      if (copy && animation instanceof CSSAnimation) {
        const counterpart = copy.getAnimations().find(item => item instanceof CSSAnimation && item.animationName === animation.animationName)
        if (counterpart) counterpart.currentTime = animation.currentTime
      }
      if (target instanceof Element && target.classList.contains('ambient-orb') && animation.playState === 'running') {
        animation.pause()
        paused.push(animation)
      }
    }
    clone.getAnimations({ subtree: true }).forEach(animation => animation.pause())
    return { host, path, remove }
  } catch (error) { remove(); throw error }
}

export function useThemeReveal(source: Ref<HTMLElement | undefined>, options: ThemeRevealOptions) {
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
  let active: { theme: Theme; frame: number; visual: ReturnType<typeof snapshot>; observer: MutationObserver; listeners: AbortController } | undefined

  function commitTheme(theme: Theme) {
    const root = source.value
    root?.classList.add('theme-commit')
    options.onThemeChange(theme)
    // 仅在提交时刷新一次样式，防止移除揭示层后按钮又从旧配色淡入。
    if (root) { void root.offsetWidth; root.classList.remove('theme-commit') }
  }

  function sound(action: (adapter: ThemeSound) => void) {
    try { if (options.sound) action(options.sound) } catch { /* 音效故障不影响主题提交。 */ }
  }

  function settle(completed = false, commit = true) {
    const current = active
    if (!current) return
    active = undefined
    cancelAnimationFrame(current.frame)
    current.observer.disconnect()
    current.listeners.abort()
    if (commit) commitTheme(current.theme)
    current.visual.remove()
    sound(adapter => completed ? adapter.finish() : adapter.stop())
  }

  function interrupt(event: Event) {
    const node = event.target
    if (node instanceof Node && active?.visual.host.contains(node)) return
    // 同一主题按钮的连点由 changeTheme 合并，不让 pointerdown 提前开启反向动画。
    if (node instanceof Element && node.closest('[data-theme-trigger]') && (event.type === 'pointerdown' || event instanceof KeyboardEvent && ['Enter', ' '].includes(event.key))) return
    settle()
  }

  function setTheme(theme: Theme) {
    if (active) settle(false, false)
    if (theme === options.getTheme()) return
    commitTheme(theme)
    sound(adapter => adapter.stop())
  }

  function changeTheme(theme: Theme, event?: MouseEvent) {
    if (active) {
      const pending = active.theme
      settle()
      if (theme !== pending) commitTheme(theme)
      return
    }
    if (theme === options.getTheme()) return
    const root = source.value
    // 快照不承诺复制媒体帧或 Shadow DOM；动态聊天、原生顶层弹窗及超长 DOM 树直接切换以防卡顿。
    const allNodes = root ? root.querySelectorAll('*') : []
    const unsupported = root?.querySelector('canvas, video, iframe, dialog[open], .typing-caret')
      || allNodes.length > 2500
      || [...allNodes].some(node => node.shadowRoot)
    // 例如移动端侧栏正在滑入时，不把仍在移动的布局当作静态快照。
    const moving = root?.querySelector('.sidebar')?.getAnimations().some(animation => animation instanceof CSSTransition && animation.transitionProperty === 'transform' && animation.playState === 'running')
    if (!root || reducedMotion.matches || options.shouldSkip() || document.hidden || unsupported || moving || !CSS.supports('clip-path', 'url(#hz-liquid-support)')) {
      commitTheme(theme)
      sound(adapter => { adapter.stop(); if (!document.hidden) adapter.feedback(theme) })
      return
    }

    let visual: ReturnType<typeof snapshot> | undefined
    try {
      const button = event?.currentTarget instanceof HTMLElement ? event.currentTarget : root.querySelector('[data-theme-trigger]')
      const origin = button?.getBoundingClientRect()
      const width = window.innerWidth
      const height = window.innerHeight
      const x = origin ? origin.left + origin.width / 2 : width - 48
      const y = origin ? origin.bottom - 2 : 60
      visual = snapshot(root, theme)
      const observer = new MutationObserver(records => {
        if (records.some(affectsSnapshot)) settle()
      })
      const listeners = new AbortController()
      const current = { theme, frame: 0, visual, observer, listeners }
      active = current
      observer.observe(root, { subtree: true, childList: true, characterData: true, attributes: true, attributeOldValue: true })
      const signal = listeners.signal
      for (const type of ['pointerdown', 'keydown', 'input', 'wheel', 'touchstart', 'scroll']) window.addEventListener(type, interrupt, { capture: true, passive: true, signal })
      window.addEventListener('resize', interrupt, { signal })
      window.addEventListener('hashchange', interrupt, { signal })
      window.visualViewport?.addEventListener('resize', interrupt, { signal })
      const duration = Math.max(600, options.duration ?? 1900)
      const start = performance.now()
      sound(adapter => adapter.begin(theme))
      const tick = (now: number) => {
        if (active !== current) return
        const progress = Math.min(1, (now - start) / duration)
        const d = liquidPath(progress, width, height, x, y)
        current.visual.path.setAttribute('d', d)
        if (progress >= LIQUID_IMPACT && current.visual.host.dataset.phase !== 'fill') current.visual.host.dataset.phase = 'fill'
        sound(adapter => adapter.update(progress))
        if (progress >= 1) settle(true)
        else current.frame = requestAnimationFrame(tick)
      }
      current.frame = requestAnimationFrame(tick)
    } catch {
      if (active) settle()
      else { visual?.remove(); commitTheme(theme); sound(adapter => adapter.stop()) }
    }
  }

  function leave() { settle(); sound(adapter => adapter.stop()) }
  function visibilityChanged() { if (document.hidden) leave() }
  function motionChanged() { if (reducedMotion.matches) leave() }
  watch(options.getTheme, () => { if (active) settle(false, false) }, { flush: 'sync' })
  document.addEventListener('visibilitychange', visibilityChanged)
  window.addEventListener('pagehide', leave)
  reducedMotion.addEventListener('change', motionChanged)
  onScopeDispose(() => {
    leave()
    document.removeEventListener('visibilitychange', visibilityChanged)
    window.removeEventListener('pagehide', leave)
    reducedMotion.removeEventListener('change', motionChanged)
  })
  return { changeTheme, setTheme }
}
