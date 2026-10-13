<script setup lang="ts">
import { onMounted, ref } from 'vue'
import AppIcon from './AppIcon.vue'

defineProps<{ title: string; busy?: boolean }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <dialog ref="dialog" class="dialog" @cancel.prevent="!busy && emit('close')" @click="($event.target === dialog && !busy) && emit('close')">
    <header class="dialog-header"><h2>{{ title }}</h2><button class="icon-button" aria-label="关闭弹窗" :disabled="busy" @click="emit('close')"><AppIcon name="close" /></button></header>
    <slot />
  </dialog>
</template>
