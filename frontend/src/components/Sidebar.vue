<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { Conversation, Page } from '../types'
import AppIcon from './AppIcon.vue'
import CompanionArt from './CompanionArt.vue'

const props = defineProps<{
  page: Page
  activeId: number | null
  conversations: Conversation[]
  loading: boolean
  error: string
  more: boolean
  open: boolean
  generating: boolean
  generatingId: number | null
  serviceConnected: boolean
}>()
const emit = defineEmits<{
  navigate: [page: Page]
  select: [id: number | null]
  create: []
  delete: [conversation: Conversation]
  deleteMany: [conversations: Conversation[]]
  loadMore: []
  retry: []
  close: []
}>()

const query = ref('')
const searchInput = ref<HTMLInputElement>()
const filtered = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) return props.conversations
  return props.conversations.filter(item => item.title.toLowerCase().includes(keyword))
})

function groupLabelFor(iso: string): string {
  const stamp = Date.parse(iso)
  if (!Number.isFinite(stamp)) return '更早'
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  if (stamp >= todayStart) return '今天'
  if (stamp >= todayStart - 6 * 86_400_000) return '近 7 天'
  return '更早'
}

const grouped = computed(() => {
  const buckets = new Map<string, Conversation[]>()
  for (const item of filtered.value) {
    const label = groupLabelFor(item.updatedAt || item.createdAt)
    const list = buckets.get(label)
    if (list) list.push(item)
    else buckets.set(label, [item])
  }
  const entries = [...buckets.entries()].map(([label, items]) => ({ label, items }))
  // 只有跨多个时间段时显示分组标头，单组时保持极简清爽。
  return { showLabels: entries.length > 1, entries }
})

const selecting = ref(false)
const selectedIds = ref<number[]>([])
const selected = computed(() => props.conversations.filter(item => selectedIds.value.includes(item.id) && item.id !== props.generatingId))
const selectable = computed(() => filtered.value.filter(item => item.id !== props.generatingId))
const allSelected = computed(() => selectable.value.length > 0 && selectable.value.every(item => selectedIds.value.includes(item.id)))
const partlySelected = computed(() => selectable.value.some(item => selectedIds.value.includes(item.id)) && !allSelected.value)

function toggleSelection(id: number) {
  if (id === props.generatingId) return
  selectedIds.value = selectedIds.value.includes(id)
    ? selectedIds.value.filter(value => value !== id)
    : [...selectedIds.value, id]
}

function toggleAll() {
  const ids = new Set(selectable.value.map(item => item.id))
  selectedIds.value = allSelected.value
    ? selectedIds.value.filter(id => !ids.has(id))
    : [...new Set([...selectedIds.value, ...ids])]
}

function toggleSelecting() {
  selecting.value = !selecting.value
  selectedIds.value = []
}

function focusSearch() {
  searchInput.value?.focus()
  searchInput.value?.select()
}

defineExpose({ focusSearch })

watch([() => props.conversations.map(item => item.id), () => props.generatingId], () => {
  const existing = new Set(props.conversations.map(item => item.id))
  selectedIds.value = selectedIds.value.filter(id => existing.has(id) && id !== props.generatingId)
  if (!props.conversations.length) selecting.value = false
})
</script>

<template>
  <div v-if="open" class="sidebar-scrim" @click="emit('close')"></div>
  <aside class="sidebar" :class="{ 'is-open': open }" aria-label="主导航">
    <a class="brand" href="#" @click.prevent="emit('select', null)">
      <span class="brand-symbol"><CompanionArt /></span>
      <span>
        <strong>HZ Agent<span class="brand-dot">.</span></strong>
        <small>你的私人 AI 空间</small>
      </span>
    </a>

    <button class="new-chat-button" @click="emit('create')">
      <AppIcon name="plus" :size="18" />
      <span>开启一段新对话</span>
      <span class="new-chat-hint">＋</span>
    </button>

    <div class="sidebar-divider"></div>

    <div class="conversation-section-heading">
      <span>最近的对话</span>
      <div class="conversation-heading-actions">
        <button
          class="text-button bulk-mode-button"
          :class="{ active: selecting }"
          :aria-label="selecting ? '退出批量选择' : '批量删除会话'"
          :disabled="loading || (!conversations.length && !selecting)"
          @click="toggleSelecting"
        >
          {{ selecting ? '取消' : '批量删除' }}
        </button>
        <button class="icon-button" aria-label="刷新会话列表" :disabled="loading" @click="emit('retry')">
          <AppIcon name="refresh" :size="14" />
        </button>
      </div>
    </div>

    <label class="sidebar-search">
      <AppIcon name="search" :size="15" />
      <input
        ref="searchInput"
        v-model="query"
        placeholder="查找已加载的对话"
        aria-label="查找已加载的对话"
      />
      <button
        v-if="query"
        type="button"
        class="icon-button search-clear"
        aria-label="清空搜索"
        @click.prevent="query = ''"
      >
        <AppIcon name="close" :size="12" />
      </button>
    </label>

    <div v-if="selecting" class="conversation-bulk-controls">
      <label>
        <input
          type="checkbox"
          aria-label="全选当前列表"
          :checked="allSelected"
          :indeterminate="partlySelected"
          :disabled="!selectable.length"
          @change="toggleAll"
        />
        全选当前列表
      </label>
      <span>已选 {{ selected.length }}</span>
      <button class="text-button bulk-delete-action" :disabled="!selected.length" @click="emit('deleteMany', selected)">
        删除所选
      </button>
      <p>仅选择当前列表，生成中的对话不可选。</p>
    </div>

    <div class="conversation-list">
      <button class="temporary-item" :class="{ active: page === 'chat' && activeId === null }" @click="emit('select', null)">
        <AppIcon name="sun" :size="16" />
        <span>临时对话</span>
        <span class="small-tag">不保存</span>
      </button>

      <div v-if="loading && !conversations.length" class="list-skeleton">
        <i></i><i></i><i></i>
      </div>

      <div v-else-if="error" class="sidebar-empty">
        <p>会话列表暂时不可用</p>
        <span>{{ error }}</span>
        <button class="text-button" @click="emit('retry')">
          重新连接 <AppIcon name="right" :size="13" />
        </button>
      </div>

      <div v-else-if="!filtered.length" class="sidebar-empty">
        <p>{{ query ? '没有匹配的对话' : '新的故事，从这里开始' }}</p>
        <span>{{ query ? '搜索范围为已加载的会话' : '保存的对话会出现在这里' }}</span>
      </div>

      <template v-for="group in grouped.entries" :key="group.label">
        <div v-if="grouped.showLabels" class="conversation-group-label">{{ group.label }}</div>
        <div
          v-for="item in group.items"
          :key="item.id"
          class="conversation-item"
          :class="{
            active: page === 'chat' && activeId === item.id,
            selecting,
            'bulk-selected': selectedIds.includes(item.id),
          }"
        >
          <input
            v-if="selecting"
            class="conversation-checkbox"
            type="checkbox"
            :aria-label="`选择会话：${item.title}`"
            :checked="selectedIds.includes(item.id)"
            :disabled="item.id === generatingId"
            @change="toggleSelection(item.id)"
          />
          <button
            class="conversation-select"
            :title="item.title"
            :disabled="selecting && item.id === generatingId"
            @click="selecting ? toggleSelection(item.id) : emit('select', item.id)"
          >
            <AppIcon name="chat" :size="15" />
            <span>{{ item.title }}</span>
          </button>
          <span v-if="selecting && item.id === generatingId" class="small-tag conversation-generating">生成中</span>
          <button
            v-if="!selecting"
            class="conversation-delete icon-button"
            :aria-label="`删除会话：${item.title}`"
            @click="emit('delete', item)"
          >
            <AppIcon name="trash" :size="14" />
          </button>
        </div>
      </template>

      <button
        v-if="more && !query && !error"
        class="load-more-conversations text-button"
        :disabled="loading"
        @click="emit('loadMore')"
      >
        {{ loading ? '加载中…' : '加载更多对话' }}
        <AppIcon name="down" :size="14" />
      </button>
    </div>

    <div class="sidebar-bottom">
      <div class="sidebar-editorial">
        <span>STAY A LITTLE LONGER</span>
        <p>有些话，<br />可以慢慢说。</p>
        <div class="editorial-doodle" aria-hidden="true"></div>
      </div>

      <div class="private-note">
        <AppIcon name="shield" :size="16" />
        <span>属于你，也只属于你</span>
      </div>

      <nav class="primary-nav sidebar-memory-nav" aria-label="记忆导航">
        <button
          :class="{ selected: page === 'memories' }"
          :aria-current="page === 'memories' ? 'page' : undefined"
          @click="emit('navigate', 'memories')"
        >
          <AppIcon name="memory" :size="19" />
          关于你的记忆
          <span v-if="page === 'memories'" class="nav-dot"></span>
        </button>
      </nav>

      <button class="settings-link" :class="{ selected: page === 'settings' }" @click="emit('navigate', 'settings')">
        <span class="user-avatar">H</span>
        <span>
          <strong>我的空间</strong>
          <small>{{ generating ? '有一段回复正在生成' : '本地 · 单用户' }}</small>
        </span>
        <AppIcon name="settings" :size="19" />
      </button>

      <div class="connection-note">
        <span class="connection-dot" :class="{ online: serviceConnected }"></span>
        {{ serviceConnected ? 'Java 服务已连接' : '等待连接 Java 服务' }}
        <span>V1.0</span>
      </div>
    </div>
  </aside>
</template>
