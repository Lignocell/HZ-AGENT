<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { renderMarkdownBlocks } from '../services/markdown'

const props = defineProps<{ content: string; showCaret?: boolean }>()
const emit = defineEmits<{ copyError: [] }>()
const container = ref<HTMLElement>()
let previousBlocks: string[] = []
const copyTimers = new Map<HTMLButtonElement, ReturnType<typeof setTimeout>>()

function htmlToElement(html: string): ChildNode | null {
  const template = document.createElement('template')
  template.innerHTML = html
  return template.content.firstElementChild || template.content.firstChild
}

// 增量修补顶层块：流式输出时只更新末尾变化块，前面段落与代码块保持原 DOM，不打断划词与复制反馈。
function syncBlocks() {
  const root = container.value
  if (!root) return
  const nextBlocks = renderMarkdownBlocks(props.content, props.showCaret, true)

  let prefix = 0
  const minLength = Math.min(previousBlocks.length, nextBlocks.length)
  while (prefix < minLength && previousBlocks[prefix] === nextBlocks[prefix]) prefix++

  while (root.childNodes.length > prefix) {
    root.lastChild?.remove()
  }
  for (let index = prefix; index < nextBlocks.length; index++) {
    const node = htmlToElement(nextBlocks[index])
    if (node) root.appendChild(node)
  }
  previousBlocks = nextBlocks
}

async function copyCode(event: MouseEvent) {
  const button = event.target instanceof Element
    ? event.target.closest<HTMLButtonElement>('button[data-copy-code]')
    : null
  const code = button?.closest('.code-block')?.querySelector('pre > code')
  if (!button || !code) return

  try {
    await navigator.clipboard.writeText(code.textContent || '')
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

onMounted(syncBlocks)
watch(() => [props.content, props.showCaret], syncBlocks)
onBeforeUnmount(() => { copyTimers.forEach(clearTimeout); copyTimers.clear() })
</script>

<template>
  <div ref="container" class="markdown-content" @click="copyCode"></div>
</template>
