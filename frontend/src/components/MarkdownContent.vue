<script setup lang="ts">
import { computed } from 'vue'
import { renderMarkdown } from '../services/markdown'

const props = defineProps<{ content: string; showCaret?: boolean }>()
// v-html 仅接收受控解析器的输出：原始 HTML 禁用、代码转义、链接协议受限。
const html = computed(() => renderMarkdown(props.content, props.showCaret))
</script>

<template>
  <div class="markdown-content" v-html="html"></div>
</template>
