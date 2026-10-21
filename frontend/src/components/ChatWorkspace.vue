<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { ChatMessage } from '../types'
import { preferences } from '../composables/usePreferences'
import AppIcon from './AppIcon.vue'
import MessageItem from './MessageItem.vue'
import CompanionArt from './CompanionArt.vue'

const props = defineProps<{ messages: ChatMessage[]; draft: string; activeId: number | null; title: string; loading: boolean; loadError: string; hasOlder: boolean; loadingOlder: boolean; generating: boolean; currentHere: boolean; stopping: boolean }>()
const emit = defineEmits<{ 'update:draft': [value: string]; send: []; stop: []; older: []; refresh: []; create: []; clear: []; copyError: [] }>()
const viewport = ref<HTMLElement>()
const input = ref<HTMLTextAreaElement>()
const nearBottom = ref(true)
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
function toBottom() { if (viewport.value) viewport.value.scrollTop = viewport.value.scrollHeight }
function followReply() { if (nearBottom.value && preferences.autoScroll) nextTick(toBottom) }
function onScroll() { const node = viewport.value; if (node) nearBottom.value = node.scrollHeight - node.scrollTop - node.clientHeight < 100 }
function choose(prompt: string) { emit('update:draft', prompt); nextTick(() => input.value?.focus()) }
function submit() {
  if (!canSend.value) return
  // 主动发送表示回到当前轮；它与阅读旧消息时不被新片段拉回底部是两种意图。
  nearBottom.value = true
  emit('send')
  nextTick(toBottom)
}
function onKey(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && preferences.enterToSend) { event.preventDefault(); submit() }
}
async function older() {
  const node = viewport.value
  if (!node) return
  const height = node.scrollHeight
  const top = node.scrollTop
  emit('older')
  const stop = watch(() => props.loadingOlder, async (value, before) => {
    if (before && !value) { await nextTick(); node.scrollTop = top + node.scrollHeight - height; stop() }
  })
}
watch(() => props.draft, () => nextTick(resize), { immediate: true })
watch(() => props.messages.at(-1)?.content, followReply)
watch(() => props.messages.length, async (length, before) => { if (length > before && !props.loadingOlder && nearBottom.value) { await nextTick(); toBottom() } })
watch(() => props.activeId, async () => { nearBottom.value = true; await nextTick(); toBottom(); resize() })
watch(() => props.loading, async (value, before) => { if (before && !value) { await nextTick(); toBottom() } })
</script>

<template>
  <section class="chat-workspace" :class="{ 'large-text': preferences.fontSize === 'large' }" aria-label="聊天空间">
    <div ref="viewport" class="chat-viewport" @scroll="onScroll">
      <div v-if="loading" class="chat-loading"><span class="spinner"></span><p>正在找回这段对话…</p></div>
      <div v-else-if="loadError" class="workspace-error"><AppIcon name="info" :size="30" /><h2>暂时无法读取这段对话</h2><p>{{ loadError }}</p><button class="button primary" @click="emit('refresh')">重新加载</button></div>
      <div v-else-if="!messages.length" class="welcome">
        <div class="welcome-signature"><CompanionArt /><span>A LITTLE SPACE, JUST FOR YOU</span></div>
        <h1>今天，有什么<span>想聊的？</span></h1>
        <p class="welcome-description">不必想好怎么开始。一个念头，一件小事，<br class="desktop-break" />或者只是想找人说说话，我都在这里。</p>
        <div class="suggestion-grid"><button v-for="(item, index) in suggestions" :key="item.title" class="suggestion-card" @click="choose(item.prompt)"><span class="suggestion-index">0{{ index + 1 }}</span><AppIcon :name="item.icon" :size="22" /><strong>{{ item.title }}</strong><span class="suggestion-description">{{ item.label }}</span><AppIcon name="right" :size="15" /></button></div>
        <div class="welcome-footnote"><AppIcon name="shield" :size="13" />让对话自然发生，让重要的事被记住</div>
      </div>
      <div v-else class="message-list">
        <div class="history-heading"><span>{{ activeId === null ? '此刻的对话' : title }}</span><button v-if="hasOlder" class="text-button" :disabled="loadingOlder" @click="older">{{ loadingOlder ? '加载中…' : '加载更早的消息' }}<AppIcon name="clock" :size="14" /></button></div>
        <MessageItem v-for="message in messages" :key="message.requestId ? `${message.role}-${message.requestId}` : message.id" :message="message" @reveal="followReply" @copy-error="emit('copyError')" />
        <div class="conversation-end"><span></span><AppIcon name="spark" :size="12" /><span></span></div>
      </div>
    </div>
    <div class="composer-area">
      <button v-if="!nearBottom && messages.length" class="latest-button" @click="toBottom"><AppIcon name="down" :size="16" />回到最新消息</button>
      <div v-if="generating && !currentHere" class="composer-context"><span class="spinner small"></span>另一段对话正在生成回复，请稍等。</div>
      <form class="composer" @submit.prevent="submit">
        <label class="sr-only" for="chat-input">输入消息</label>
        <textarea id="chat-input" ref="input" :value="draft" rows="1" maxlength="2000" placeholder="把想说的话，写在这里…" :disabled="loading || !!loadError" @input="emit('update:draft', ($event.target as HTMLTextAreaElement).value)" @keydown="onKey"></textarea>
        <div class="composer-toolbar"><div class="composer-mode"><AppIcon :name="activeId === null ? 'sun' : 'chat'" :size="15" /><span>{{ activeId === null ? '临时对话' : '会话对话' }}</span><span class="composer-mode-divider"></span><span>本地 AI</span></div><span class="character-count" :class="{ 'near-limit': draft.length > 1800 }">{{ draft.length }}<span> / 2000</span></span><button v-if="currentHere" class="send-button stop-button" type="button" :disabled="stopping" :aria-label="stopping ? '正在停止' : '停止生成'" @click="emit('stop')"><span v-if="stopping" class="spinner small"></span><AppIcon v-else name="stop" :size="16" /></button><button v-else class="send-button" type="submit" :disabled="!canSend" aria-label="发送消息"><AppIcon name="arrow" :size="20" /></button></div>
      </form>
      <div class="composer-caption"><span>{{ activeId === null ? '临时对话不写入历史，也不具备跨轮上下文。' : '回复保存后显示为已完成；目前不携带历史上下文。' }}</span><span class="keyboard-hint">{{ preferences.enterToSend ? 'Enter 发送 · Shift + Enter 换行' : 'Enter 换行 · 点击按钮发送' }}</span></div>
      <div v-if="activeId === null" class="temporary-actions"><button class="text-button" @click="emit('create')">想留下这段故事？开启保存会话 <AppIcon name="right" :size="13" /></button><button v-if="messages.length" class="text-button muted" :disabled="currentHere" @click="emit('clear')">清空临时对话</button></div>
    </div>
  </section>
</template>
