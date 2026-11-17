<script setup lang="ts">
import { computed, onBeforeUnmount } from 'vue'
import { renderMarkdown } from '../services/markdown'

const props = defineProps<{ content: string; showCaret?: boolean }>()
const emit = defineEmits<{ copyError: [] }>()
// v-html 仅接收受控解析器的输出：原始 HTML 禁用、代码转义、链接协议受限。
const html = computed(() => renderMarkdown(props.content, props.showCaret))
const copyTimers = new Map<HTMLButtonElement, ReturnType<typeof setTimeout>>()

async function copyCode(event: MouseEvent) {
  const button = event.target instanceof Element
    ? event.target.closest<HTMLButtonElement>('button[data-copy-code]')
    : null
  const code = button?.closest('.code-block')?.querySelector('pre > code')
  if (!button || !code) return

  try {
    await navigator.clipboard.writeText(code.textContent || '')
    // 流式更新可能已替换这段 HTML，只给仍在页面上的按钮显示反馈。
    if (!button.isConnected) return
    const previous = copyTimers.get(button)
    if (previous !== undefined) clearTimeout(previous)
    button.dataset.copied = 'true'
    button.title = 'Copied'
    button.setAttribute('aria-label', '代码已复制')
    copyTimers.set(button, setTimeout(() => {
      delete button.dataset.copied
      button.title = 'Copy code'
      button.setAttribute('aria-label', '复制代码')
      copyTimers.delete(button)
    }, 1800))
  } catch { emit('copyError') }
}

onBeforeUnmount(() => { copyTimers.forEach(clearTimeout); copyTimers.clear() })
</script>

<template>
  <div class="markdown-content" @click="copyCode" v-html="html"></div>
</template>
