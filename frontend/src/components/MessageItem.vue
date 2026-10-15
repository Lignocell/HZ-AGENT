<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ChatMessage } from '../types'
import AppIcon from './AppIcon.vue'
import CompanionArt from './CompanionArt.vue'

const props = defineProps<{ message: ChatMessage }>()
const emit = defineEmits<{ copyError: [] }>()
const copied = ref(false)
const showDetails = ref(false)
const labels: Record<string, string> = { generating: '正在生成', completed: '已完成', cancelled: '已取消', failed: '生成失败', interrupted: '已中断' }
const blocks = computed(() => {
  // 不接受模型 HTML；代码围栏只渲染为纯文本，避免把模型输出当可执行网页。
  const segments = props.message.content.split(/(```[^\n]*\n[\s\S]*?(?:```|$))/g).filter(Boolean)
  return segments.map(text => {
    if (!text.startsWith('```')) return { code: false, language: '', text }
    const newline = text.indexOf('\n')
    return { code: true, language: text.slice(3, newline).trim(), text: text.slice(newline + 1).replace(/```$/, '') }
  })
})
const formatMs = (ms?: number) => ms === undefined ? '未提供' : `${(ms / 1000).toFixed(2)} 秒`
async function copy() {
  try { await navigator.clipboard.writeText(props.message.content); copied.value = true; setTimeout(() => { copied.value = false }, 1800) }
  catch { emit('copyError') }
}
</script>

<template>
  <article class="message" :class="[`message-${message.role}`, { 'message-incomplete': ['failed', 'interrupted'].includes(message.status) }]">
    <div v-if="message.role !== 'user'" class="message-avatar"><CompanionArt /></div>
    <div class="message-body">
      <div v-if="message.role !== 'user'" class="message-heading"><strong>HZ Agent</strong><span v-if="message.model">{{ message.model }}</span><span v-if="message.status === 'generating'" class="generating-label">{{ message.content ? '正在回复' : '正在思考' }}</span></div>
      <div class="message-content">
        <template v-for="(block, index) in blocks" :key="index"><div v-if="block.code" class="code-block"><span class="code-language">{{ block.language || '代码' }}</span><pre><code>{{ block.text }}</code></pre></div><p v-else>{{ block.text }}</p></template>
        <span v-if="message.status === 'generating' && !message.content" class="typing-dots" aria-label="等待回复"><i></i><i></i><i></i></span>
        <span v-else-if="message.status === 'generating'" class="typing-caret" aria-hidden="true"></span>
        <p v-if="!message.content && message.status !== 'generating'" class="empty-message">{{ message.role === 'assistant' ? '没有收到回复内容' : '空消息' }}</p>
      </div>
      <p v-if="message.notice" class="message-notice"><AppIcon name="info" :size="14" />{{ message.notice }}</p>
      <div v-if="message.role === 'assistant' && message.status !== 'generating'" class="message-footer">
        <span class="message-state" :class="{ warning: message.status !== 'completed' }">{{ labels[message.status] || message.status }}</span>
        <span v-if="message.saveState === 'unsaved'" class="save-warning">未保存</span><span v-else-if="message.saveState === 'unknown'" class="save-warning">保存状态待确认</span><span v-else-if="message.saveState === 'temporary'">仅本次打开可见</span>
        <button v-if="message.content" class="icon-button" :aria-label="copied ? '已复制' : '复制回复'" @click="copy"><AppIcon :name="copied ? 'check' : 'copy'" :size="15" /></button>
        <button class="text-button details-button" :aria-expanded="showDetails" @click="showDetails = !showDetails">详情<AppIcon name="down" :size="12" /></button>
      </div>
      <span v-else-if="message.role === 'user' && message.saveState === 'unsaved'" class="save-warning">用户消息未保存</span>
      <dl v-if="showDetails" class="message-details"><div><dt>页面首片段</dt><dd>{{ formatMs(message.stats?.firstChunkMs) }}</dd></div><div><dt>页面总耗时</dt><dd>{{ formatMs(message.stats?.elapsedMs) }}</dd></div><div><dt>输入 / 输出 Token</dt><dd>{{ message.stats?.inputTokens ?? '—' }} / {{ message.stats?.outputTokens ?? '—' }}</dd></div><div><dt>生成速度</dt><dd>{{ message.stats?.tokensPerSecond === undefined ? '未提供' : `${message.stats.tokensPerSecond.toFixed(1)} token/s` }}</dd></div><div v-if="message.stats?.finishReason"><dt>结束原因</dt><dd>{{ message.stats.finishReason }}</dd></div><div v-if="message.stats?.memoryStatus"><dt>记忆任务</dt><dd>{{ ({ pending: '等待处理', running: '处理中', succeeded: '处理完成', failed: '抽取失败', disabled: '未启用' })[message.stats.memoryStatus] }}</dd></div><div v-if="message.stats?.retrievalDegraded"><dt>记忆检索</dt><dd>已降级，使用画像与会话历史</dd></div><div v-if="message.errorCode"><dt>错误码</dt><dd>{{ message.errorCode }}</dd></div><div v-if="message.requestId" class="request-id"><dt>请求编号</dt><dd>{{ message.requestId }}</dd></div></dl>
    </div>
  </article>
</template>
