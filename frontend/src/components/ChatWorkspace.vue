<script setup lang="ts">
import { computed, nextTick, onScopeDispose, ref, watch } from 'vue'
import type { ChatMessage } from '../types'
import { preferences } from '../composables/usePreferences'
import AppIcon from './AppIcon.vue'
import MessageItem from './MessageItem.vue'
import CompanionArt from './CompanionArt.vue'

const props = defineProps<{
  messages: ChatMessage[]
  draft: string
  activeId: number | null
  title: string
  loading: boolean
  loadError: string
  hasOlder: boolean
  loadingOlder: boolean
  loadOlder: () => Promise<void>
  generating: boolean
  currentHere: boolean
  stopping: boolean
}>()
const emit = defineEmits<{
  'update:draft': [value: string]
  send: []
  stop: []
  refresh: []
  create: []
  clear: []
  copyError: []
}>()

const viewport = ref<HTMLElement>()
const input = ref<HTMLTextAreaElement>()
const nearBottom = ref(true)
const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
let scrollingToLatest = false
let scrollFrame: number | undefined
let scrollVersion = 0
let previousScrollTop = 0
let touchY: number | null = null
const olderPending = ref(false)
let historyRequest: { id: number; node: HTMLElement } | null = null

const canSend = computed(() => props.draft.trim().length > 0 && !props.generating && !props.loading && !props.loadError)
const suggestions = [
  { icon: 'sun', title: '聊聊今天', label: '给日常留一点空间', prompt: '我想跟你聊聊今天发生的事。' },
  { icon: 'bulb', title: '理清一个想法', label: '一起找个新的角度', prompt: '我有一个想法，想请你帮我一起理清思路。' },
  { icon: 'leaf', title: '分享一件小事', label: '让重要的事被看见', prompt: '我想分享一件最近让我印象深刻的小事。' },
]

function resize() {
  if (!input.value) return
  input.value.style.height = 'auto'
  input.value.style.height = `${Math.min(input.value.scrollHeight, 180)}px`
}

function cancelScrollAnimation() {
  scrollVersion++
  if (scrollFrame !== undefined) cancelAnimationFrame(scrollFrame)
  scrollFrame = undefined
  scrollingToLatest = false
}

function toBottom() {
  // 新消息与逐字显示的跟随更新，不能把主动滚动的中间帧直接跳到终点。
  if (!scrollingToLatest && viewport.value) {
    viewport.value.scrollTop = viewport.value.scrollHeight
    previousScrollTop = viewport.value.scrollTop
  }
}

function scrollToLatest() {
  cancelScrollAnimation()
  const version = scrollVersion
  scrollingToLatest = true
  nearBottom.value = true
  nextTick(() => {
    if (version !== scrollVersion) return
    const node = viewport.value
    if (!node) { cancelScrollAnimation(); return }
    const startTop = node.scrollTop
    const startedAt = performance.now()
    if (reducedMotion.matches || node.scrollHeight - node.clientHeight - startTop < 2) {
      scrollingToLatest = false
      toBottom()
      return
    }
    const tick = (now: number) => {
      if (version !== scrollVersion) return
      const progress = reducedMotion.matches ? 1 : Math.min((now - startedAt) / 200, 1)
      const eased = 1 - Math.pow(1 - progress, 3)
      // 回复还在渐显时，高度会增长，每帧重新计算底部。
      const bottom = Math.max(0, node.scrollHeight - node.clientHeight)
      node.scrollTop = startTop + (bottom - startTop) * eased
      if (progress < 1) scrollFrame = requestAnimationFrame(tick)
      else {
        scrollFrame = undefined
        scrollingToLatest = false
        nearBottom.value = true
      }
    }
    scrollFrame = requestAnimationFrame(tick)
  })
}

function interruptScroll() {
  if (!scrollingToLatest) return
  cancelScrollAnimation()
  nearBottom.value = false
}

function onViewportKey(event: KeyboardEvent) {
  if (['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', ' '].includes(event.key)) interruptScroll()
  if (['ArrowUp', 'PageUp', 'Home'].includes(event.key)) maybeLoadOlder()
}

function maybeLoadOlder() {
  if (viewport.value && viewport.value.scrollTop <= 160) void older()
}

function onWheel(event: WheelEvent) {
  interruptScroll()
  if (event.deltaY < 0) maybeLoadOlder()
}

function onTouchStart(event: TouchEvent) {
  interruptScroll()
  touchY = event.touches[0]?.clientY ?? null
}

function onTouchMove(event: TouchEvent) {
  const y = event.touches[0]?.clientY ?? null
  if (y !== null && touchY !== null && y > touchY) maybeLoadOlder()
  touchY = y
}

function followReply() {
  if (nearBottom.value) nextTick(() => {
    if (nearBottom.value) toBottom()
  })
}

function onScroll() {
  const node = viewport.value
  if (!node) return
  const movingUp = node.scrollTop < previousScrollTop - 1
  previousScrollTop = node.scrollTop
  if (scrollingToLatest) return
  nearBottom.value = node.scrollHeight - node.scrollTop - node.clientHeight < 100
  if (movingUp) maybeLoadOlder()
}

function choose(prompt: string) {
  emit('update:draft', prompt)
  nextTick(() => {
    resize()
    input.value?.focus()
  })
}

function submit() {
  if (!canSend.value) return
  // 主动发送表示回到当前轮；它与阅读旧消息时不被新片段拉回底部是两种意图。
  nearBottom.value = true
  emit('send')
  scrollToLatest()
}

function onKey(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && preferences.enterToSend) {
    event.preventDefault()
    submit()
  }
}

async function older() {
  const node = viewport.value
  if (!node || props.activeId === null || !props.hasOlder || props.loading || props.loadingOlder || olderPending.value || scrollingToLatest) return
  if (!props.messages.some(message => typeof message.sequence === 'number')) return
  const request = { id: props.activeId, node }
  historyRequest = request
  olderPending.value = true
  nearBottom.value = false
  const viewportTop = node.getBoundingClientRect().top
  const anchor = Array.from(node.querySelectorAll<HTMLElement>('.message')).find(message => message.getBoundingClientRect().bottom > viewportTop)
  const anchorOffset = anchor ? anchor.getBoundingClientRect().top - viewportTop : 0
  const height = node.scrollHeight
  const top = node.scrollTop
  try {
    await props.loadOlder()
    await nextTick()
    if (historyRequest !== request || props.activeId !== request.id) return
    // 用户等待期间主动回到最新一轮时，不再用历史锚点覆盖其意图。
    if (scrollingToLatest) return
    if (nearBottom.value) { toBottom(); return }
    if (anchor?.isConnected) {
      const offset = anchor.getBoundingClientRect().top - node.getBoundingClientRect().top
      // 保留当前阅读位置，也计入请求期间用户继续滚动的距离。
      node.scrollTop += offset - anchorOffset + node.scrollTop - top
    } else {
      node.scrollTop += node.scrollHeight - height
    }
    previousScrollTop = node.scrollTop
  } finally {
    if (historyRequest === request) { historyRequest = null; olderPending.value = false }
  }
}

watch(() => props.draft, () => nextTick(resize), { immediate: true })
watch(() => props.messages.at(-1)?.content, followReply)
watch(() => props.messages.length, async (length, before) => {
  if (length > before && !props.loadingOlder && nearBottom.value) {
    await nextTick()
    if (nearBottom.value) toBottom()
  }
})
watch(() => props.activeId, async () => {
  cancelScrollAnimation()
  historyRequest = null
  olderPending.value = false
  previousScrollTop = 0
  nearBottom.value = true
  await nextTick()
  toBottom()
  resize()
})
watch(() => props.loading, async (value, before) => {
  if (value) {
    cancelScrollAnimation()
    historyRequest = null
    olderPending.value = false
  }
  if (before && !value) {
    await nextTick()
    toBottom()
  }
})
onScopeDispose(cancelScrollAnimation)
</script>

<template>
  <section class="chat-workspace" :class="{ 'large-text': preferences.fontSize === 'large' }" aria-label="聊天空间">
    <div
      ref="viewport"
      class="chat-viewport"
      @scroll="onScroll"
      @wheel.passive="onWheel"
      @touchstart.passive="onTouchStart"
      @touchmove.passive="onTouchMove"
      @pointerdown="interruptScroll"
      @keydown="onViewportKey"
    >
      <div v-if="loading" class="chat-loading">
        <span class="spinner"></span>
        <p>正在找回这段对话…</p>
      </div>

      <div v-else-if="loadError" class="workspace-error">
        <AppIcon name="info" :size="30" />
        <h2>暂时无法读取这段对话</h2>
        <p>{{ loadError }}</p>
        <button class="button primary" @click="emit('refresh')">重新加载</button>
      </div>

      <div v-else-if="!messages.length" class="welcome">
        <div class="welcome-signature">
          <CompanionArt />
          <span>A LITTLE SPACE, JUST FOR YOU</span>
        </div>
        <h1>今天，有什么<span>想聊的？</span></h1>
        <p class="welcome-description">
          不必想好怎么开始。一个念头，一件小事，<br class="desktop-break" />或者只是想找人说说话，我都在这里。
        </p>
        <div class="suggestion-grid">
          <button v-for="(item, index) in suggestions" :key="item.title" class="suggestion-card" @click="choose(item.prompt)">
            <span class="suggestion-index">0{{ index + 1 }}</span>
            <AppIcon :name="item.icon" :size="22" />
            <strong>{{ item.title }}</strong>
            <span class="suggestion-description">{{ item.label }}</span>
            <AppIcon name="right" :size="15" />
          </button>
        </div>
        <div class="welcome-footnote">
          <AppIcon name="shield" :size="13" />让对话自然发生，让重要的事被记住
        </div>
      </div>

      <div v-else class="message-list">
        <div class="history-heading">
          <span>{{ activeId === null ? '此刻的对话' : title }}</span>
          <button
            v-if="hasOlder"
            class="text-button"
            aria-label="加载更早的消息"
            title="接近顶部时自动加载，也可点击手动加载"
            :disabled="loadingOlder || olderPending"
            @click="older"
          >
            {{ loadingOlder || olderPending ? '正在加载…' : '上滑自动加载更早消息' }}
            <AppIcon name="clock" :size="14" />
          </button>
          <span v-else-if="activeId !== null">已到最早消息</span>
        </div>

        <MessageItem
          v-for="message in messages"
          :key="message.requestId ? `${message.role}-${message.requestId}` : message.id"
          :message="message"
          :can-refresh="activeId !== null && !currentHere"
          @reveal="followReply"
          @copy-error="emit('copyError')"
          @reuse="choose"
          @refresh="emit('refresh')"
        />

        <div class="conversation-end">
          <span></span><AppIcon name="spark" :size="12" /><span></span>
        </div>
      </div>
    </div>

    <div class="composer-area">
      <button v-if="!nearBottom && messages.length" class="latest-button" @click="scrollToLatest">
        <AppIcon name="down" :size="16" />回到最新消息
      </button>

      <div v-if="generating && !currentHere" class="composer-context">
        <span class="spinner small"></span>另一段对话正在生成回复，请稍等。
      </div>

      <form class="composer" @submit.prevent="submit">
        <label class="sr-only" for="chat-input">输入消息</label>
        <textarea
          id="chat-input"
          ref="input"
          :value="draft"
          rows="1"
          maxlength="2000"
          placeholder="把想说的话，写在这里…"
          :disabled="loading || !!loadError"
          @input="emit('update:draft', ($event.target as HTMLTextAreaElement).value)"
          @keydown="onKey"
        ></textarea>

        <div class="composer-toolbar">
          <div class="composer-mode">
            <AppIcon :name="activeId === null ? 'sun' : 'chat'" :size="15" />
            <span>{{ activeId === null ? '临时对话' : '会话对话' }}</span>
            <span class="composer-mode-divider"></span>
            <span>本地 AI</span>
          </div>

          <span class="character-count" :class="{ 'near-limit': draft.length > 1800 }">
            {{ draft.length }}<span> / 2000</span>
          </span>

          <button
            v-if="currentHere"
            class="send-button stop-button"
            type="button"
            :disabled="stopping"
            :aria-label="stopping ? '正在停止' : '停止生成'"
            @click="emit('stop')"
          >
            <span v-if="stopping" class="spinner small"></span>
            <AppIcon v-else name="stop" :size="16" />
          </button>

          <button v-else class="send-button" type="submit" :disabled="!canSend" aria-label="发送消息">
            <AppIcon name="arrow" :size="20" />
          </button>
        </div>
      </form>

      <div class="composer-caption">
        <span>{{ activeId === null ? '临时对话不写入历史，也不具备跨轮上下文。' : '保存会话支持多轮上下文；回复是否保存以服务端确认为准。' }}</span>
        <span class="keyboard-hint">{{ preferences.enterToSend ? 'Enter 发送 · Shift + Enter 换行' : 'Enter 换行 · 点击按钮发送' }}</span>
      </div>

      <div v-if="activeId === null" class="temporary-actions">
        <button class="text-button" @click="emit('create')">
          想留下这段故事？开启保存会话 <AppIcon name="right" :size="13" />
        </button>
        <button v-if="messages.length" class="text-button muted" :disabled="currentHere" @click="emit('clear')">
          清空临时对话
        </button>
      </div>
    </div>
  </section>
</template>
