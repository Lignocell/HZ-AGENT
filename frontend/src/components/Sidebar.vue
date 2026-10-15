<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Conversation, Page } from '../types'
import AppIcon from './AppIcon.vue'
import CompanionArt from './CompanionArt.vue'

const props = defineProps<{ page: Page; activeId: number | null; conversations: Conversation[]; loading: boolean; error: string; more: boolean; open: boolean; generating: boolean; serviceConnected: boolean }>()
const emit = defineEmits<{ navigate: [page: Page]; select: [id: number | null]; create: []; delete: [conversation: Conversation]; loadMore: []; retry: []; close: [] }>()
const query = ref('')
const filtered = computed(() => props.conversations.filter(item => item.title.toLowerCase().includes(query.value.trim().toLowerCase())))
const navigation = [{ page: 'chat' as const, label: '对话空间', icon: 'chat' }, { page: 'memories' as const, label: '关于你的记忆', icon: 'memory' }]
</script>

<template>
  <div v-if="open" class="sidebar-scrim" @click="emit('close')"></div>
  <aside class="sidebar" :class="{ 'is-open': open }" aria-label="主导航">
    <a class="brand" href="#" @click.prevent="emit('select', null)">
      <span class="brand-symbol"><CompanionArt /></span>
      <span><strong>HZ Agent<span class="brand-dot">.</span></strong><small>你的私人 AI 空间</small></span>
    </a>
    <button class="new-chat-button" @click="emit('create')"><AppIcon name="plus" :size="18" /><span>开启一段新对话</span><span class="new-chat-hint">＋</span></button>
    <nav class="primary-nav">
      <button v-for="item in navigation" :key="item.page" :class="{ selected: page === item.page }" :aria-current="page === item.page ? 'page' : undefined" @click="emit('navigate', item.page)"><AppIcon :name="item.icon" :size="19" />{{ item.label }}<span v-if="page === item.page" class="nav-dot"></span></button>
    </nav>
    <div class="sidebar-divider"></div>
    <div class="conversation-section-heading"><span>最近的对话</span><button class="icon-button" aria-label="刷新会话列表" :disabled="loading" @click="emit('retry')"><AppIcon name="refresh" :size="14" /></button></div>
    <label class="sidebar-search"><AppIcon name="search" :size="15" /><input v-model="query" placeholder="查找已加载的对话" aria-label="查找已加载的对话" /></label>
    <div class="conversation-list">
      <button class="temporary-item" :class="{ active: page === 'chat' && activeId === null }" @click="emit('select', null)"><AppIcon name="sun" :size="16" /><span>临时对话</span><span class="small-tag">不保存</span></button>
      <div v-if="loading && !conversations.length" class="list-skeleton"><i></i><i></i><i></i></div>
      <div v-else-if="error" class="sidebar-empty"><p>会话列表暂时不可用</p><span>{{ error }}</span><button class="text-button" @click="emit('retry')">重新连接 <AppIcon name="right" :size="13" /></button></div>
      <div v-else-if="!filtered.length" class="sidebar-empty"><p>{{ query ? '没有匹配的对话' : '新的故事，从这里开始' }}</p><span>{{ query ? '搜索范围为已加载的会话' : '保存的对话会出现在这里' }}</span></div>
      <div v-for="item in filtered" :key="item.id" class="conversation-item" :class="{ active: page === 'chat' && activeId === item.id }">
        <button class="conversation-select" @click="emit('select', item.id)"><AppIcon name="chat" :size="15" /><span>{{ item.title }}</span></button>
        <button class="conversation-delete icon-button" :aria-label="`删除会话：${item.title}`" @click="emit('delete', item)"><AppIcon name="trash" :size="14" /></button>
      </div>
      <button v-if="more && !query && !error" class="load-more-conversations text-button" :disabled="loading" @click="emit('loadMore')">{{ loading ? '加载中…' : '加载更多对话' }}<AppIcon name="down" :size="14" /></button>
    </div>
    <div class="sidebar-bottom">
      <div class="sidebar-editorial"><span>STAY A LITTLE LONGER</span><p>有些话，<br />可以慢慢说。</p><div class="editorial-doodle" aria-hidden="true"></div></div>
      <div class="private-note"><AppIcon name="shield" :size="16" /><span>属于你，也只属于你</span></div>
      <button class="settings-link" :class="{ selected: page === 'settings' }" @click="emit('navigate', 'settings')"><span class="user-avatar">H</span><span><strong>我的空间</strong><small>{{ generating ? '有一段回复正在生成' : '本地 · 单用户' }}</small></span><AppIcon name="settings" :size="19" /></button>
      <div class="connection-note"><span class="connection-dot" :class="{ online: serviceConnected }"></span>{{ serviceConnected ? 'Java 服务已连接' : '等待连接 Java 服务' }}<span>V1.0</span></div>
    </div>
  </aside>
</template>
