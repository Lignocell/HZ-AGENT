import { computed, onScopeDispose, ref, watch } from 'vue'
import type { ChatMessage } from '../types'

// 切回会话时不重播已收到的文字，但后续新片段仍需平滑显示。
const presented = new WeakSet<ChatMessage>()
const segmenter = new Intl.Segmenter('zh', { granularity: 'grapheme' })

export function useMessageReveal(getMessage: () => ChatMessage) {
  const original = getMessage()
  let animate = original.role === 'assistant' && original.animate === true
  const firstPresentation = !presented.has(original)
  presented.add(original)
  const text = ref(animate && firstPresentation ? '' : original.content)
  const revealing = computed(() => text.value !== getMessage().content)
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
  let target = original.content
  let frame: number | undefined
  let lastAt = 0
  let credit = 0
  let finishBy: number | undefined

  function cancelFrame() {
    if (frame !== undefined) cancelAnimationFrame(frame)
    frame = undefined
    credit = 0
  }

  function flush() {
    cancelFrame()
    text.value = getMessage().content
  }

  function tick(now: number) {
    frame = undefined
    if (document.hidden || reducedMotion.matches) { flush(); return }
    if (finishBy !== undefined && now >= finishBy) { flush(); return }

    const remaining = target.length - text.value.length
    // 正常约每秒 60 字；积压时加速，done 后最多再播放约 1.2 秒。
    let speed = Math.max(60, remaining / 1.2)
    if (finishBy !== undefined) speed = Math.max(speed, remaining / ((finishBy - now) / 1000))
    credit += Math.min(now - lastAt, 64) / 1000 * speed
    lastAt = now
    const count = Math.floor(credit)
    if (count > 0) {
      const rest = target.slice(text.value.length)
      let end = 0
      let consumed = 0
      // 按可见字符推进，不拆开 emoji、组合音标等字素。
      for (const part of segmenter.segment(rest)) {
        end = part.index + part.segment.length
        if (++consumed >= count) break
      }
      text.value = target.slice(0, text.value.length + end)
      credit -= consumed
    }
    if (text.value !== target) frame = requestAnimationFrame(tick)
    else credit = 0
  }

  watch(() => [getMessage(), getMessage().content, getMessage().status] as const, ([message, content, status]) => {
    // 历史刷新或正文替换应立即采用新内容，不继续播放旧队列。
    if (message !== original || !content.startsWith(target)) animate = false
    target = content
    if (!animate || reducedMotion.matches || document.hidden || !['generating', 'completed'].includes(status)) {
      flush()
      return
    }
    if (status === 'completed' && text.value !== target && finishBy === undefined) finishBy = performance.now() + 1200
    if (text.value !== target && frame === undefined) {
      lastAt = performance.now()
      frame = requestAnimationFrame(tick)
    }
  }, { immediate: true })

  function onVisibility() { if (document.hidden) flush() }
  function onMotionChange() { if (reducedMotion.matches) flush() }
  document.addEventListener('visibilitychange', onVisibility)
  reducedMotion.addEventListener('change', onMotionChange)
  onScopeDispose(() => {
    cancelFrame()
    document.removeEventListener('visibilitychange', onVisibility)
    reducedMotion.removeEventListener('change', onMotionChange)
  })

  return { text, revealing }
}
