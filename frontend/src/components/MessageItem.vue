<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { ChatMessage } from '../types'
import { useMessageReveal } from '../composables/useMessageReveal'
import AppIcon from './AppIcon.vue'
import CompanionArt from './CompanionArt.vue'
import MarkdownContent from './MarkdownContent.vue'

const props = defineProps<{ message: ChatMessage; canRefresh?: boolean }>()
const emit = defineEmits<{ copyError: []; reveal: []; reuse: [content: string]; refresh: [] }>()

const copied = ref(false)
let copyTimer: ReturnType<typeof setTimeout> | undefined
const showDetails = ref(false)
const { text: displayContent, revealing } = useMessageReveal(() => props.message)
const showCaret = computed(() => props.message.role === 'assistant' && (props.message.status === 'generating' || revealing.value))
const outputLimited = computed(() => props.message.role === 'assistant' && props.message.status === 'completed' && props.message.stats?.finishReason === 'length')
const needsHistoryCheck = computed(() =>
  props.canRefresh
  && props.message.role === 'assistant'
  && props.message.status !== 'generating'
  && (props.message.status === 'interrupted' || props.message.saveState === 'unknown'),
)

const timeInfo = computed(() => {
  const iso = props.message.createdAt
  if (!iso) return null
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return null
  const now = new Date()
  const sameDay = date.getFullYear() === now.getFullYear() && date.getMonth() === now.getMonth() && date.getDate() === now.getDate()
  const short = sameDay
    ? date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
    : date.toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })
  return { short, full: date.toLocaleString('zh-CN') }
})

watch(displayContent, () => emit('reveal'))
const labels: Record<string, string> = { generating: '正在生成', completed: '已完成', cancelled: '已取消', failed: '生成失败', interrupted: '已中断' }
const formatMs = (ms?: number) => ms === undefined ? '未提供' : `${(ms / 1000).toFixed(2)} 秒`

async function copy() {
  try {
    await navigator.clipboard.writeText(props.message.content)
    copied.value = true
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 1800)
  } catch { emit('copyError') }
}

onBeforeUnmount(() => { if (copyTimer) clearTimeout(copyTimer) })
</script>

<template>
  <article
    class="message"
    :class="[`message-${message.role}`, { 'message-incomplete': ['failed', 'interrupted'].includes(message.status) }]"
  >
    <div v-if="message.role !== 'user'" class="message-avatar">
      <CompanionArt />
    </div>

    <div class="message-body">
      <template v-if="message.role === 'user'">
        <div class="message-user-bubble">
          <div class="message-content">
            <p>{{ displayContent }}</p>
            <p v-if="!displayContent" class="empty-message">空消息</p>
          </div>
        </div>
        <div class="message-user-meta">
          <span v-if="message.saveState === 'unsaved'" class="save-warning">用户消息未保存</span>
          <time v-if="timeInfo" class="message-time" :datetime="message.createdAt" :title="timeInfo.full">{{ timeInfo.short }}</time>
          <div v-if="message.content" class="message-user-actions">
            <button class="icon-button" :aria-label="copied ? '已复制' : '复制消息'" :title="copied ? '已复制' : '复制消息'" @click="copy">
              <AppIcon :name="copied ? 'check' : 'copy'" :size="14" />
            </button>
            <button class="icon-button" aria-label="填回输入框" title="填回输入框" @click="emit('reuse', message.content)">
              <AppIcon name="edit" :size="14" />
            </button>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="message-heading">
          <strong>HZ Agent</strong>
          <span v-if="message.model">{{ message.model }}</span>
          <time v-if="timeInfo" class="message-time" :datetime="message.createdAt" :title="timeInfo.full">{{ timeInfo.short }}</time>
          <span v-if="message.status === 'generating'" class="generating-label">{{ displayContent ? '正在回复' : '正在思考' }}</span>
          <span v-else-if="revealing" class="generating-label">正在显示</span>
        </div>

        <div class="message-content">
          <MarkdownContent
            v-if="message.role === 'assistant'"
            :content="displayContent"
            :show-caret="showCaret && !!displayContent"
            @copy-error="emit('copyError')"
          />
          <p v-else>{{ displayContent }}</p>
          <span v-if="message.status === 'generating' && !displayContent" class="typing-dots" aria-label="等待回复">
            <i></i><i></i><i></i>
          </span>
          <span v-else-if="showCaret && !displayContent" class="typing-caret" aria-hidden="true"></span>
          <p v-if="!displayContent && !showCaret" class="empty-message">
            {{ message.role === 'assistant' ? '没有收到回复内容' : '空消息' }}
          </p>
        </div>

        <p v-if="message.notice" class="message-notice">
          <AppIcon name="info" :size="14" />{{ message.notice }}
        </p>

        <p v-if="outputLimited" class="message-notice" role="status">
          <AppIcon name="info" :size="14" />已达到单次输出上限，内容可能未写完。可缩小问题范围，或提高后端输出上限后重新提问。
        </p>

        <div v-if="message.role === 'assistant' && message.status !== 'generating'" class="message-footer">
          <span class="message-state" :class="{ warning: message.status !== 'completed' || outputLimited }">
            {{ outputLimited ? '已结束' : labels[message.status] || message.status }}
          </span>
          <span v-if="message.saveState === 'unsaved'" class="save-warning">未保存</span>
          <span v-else-if="message.saveState === 'unknown'" class="save-warning">保存状态待确认</span>
          <span v-else-if="message.saveState === 'temporary'">仅本次打开可见</span>

          <button v-if="message.content" class="icon-button" :aria-label="copied ? '已复制' : '复制回复'" :title="copied ? '已复制' : '复制回复'" @click="copy">
            <AppIcon :name="copied ? 'check' : 'copy'" :size="15" />
          </button>

          <button v-if="needsHistoryCheck" class="text-button" @click="emit('refresh')">
            <AppIcon name="refresh" :size="13" />刷新核对
          </button>

          <button class="text-button details-button" :aria-expanded="showDetails" @click="showDetails = !showDetails">
            详情<AppIcon name="down" :size="12" />
          </button>
        </div>

        <dl v-if="showDetails" class="message-details">
          <div><dt>页面首片段</dt><dd>{{ formatMs(message.stats?.firstChunkMs) }}</dd></div>
          <div><dt>页面总耗时</dt><dd>{{ formatMs(message.stats?.elapsedMs) }}</dd></div>
          <div><dt>输入 / 输出 Token</dt><dd>{{ message.stats?.inputTokens ?? '—' }} / {{ message.stats?.outputTokens ?? '—' }}</dd></div>
          <div><dt>生成速度</dt><dd>{{ message.stats?.tokensPerSecond === undefined ? '未提供' : `${message.stats.tokensPerSecond.toFixed(1)} token/s` }}</dd></div>
          <div v-if="message.stats?.finishReason"><dt>结束原因</dt><dd>{{ message.stats.finishReason }}</dd></div>
          <div v-if="message.stats?.retrievalDegraded"><dt>记忆检索</dt><dd>已降级，使用画像与会话历史</dd></div>
          <div v-if="message.errorCode"><dt>错误码</dt><dd>{{ message.errorCode }}</dd></div>
          <div v-if="message.requestId" class="request-id"><dt>请求编号</dt><dd>{{ message.requestId }}</dd></div>
        </dl>
      </template>
    </div>
  </article>
</template>
