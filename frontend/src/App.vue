<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import Sidebar from './components/Sidebar.vue'
import AppIcon from './components/AppIcon.vue'
import AppDialog from './components/AppDialog.vue'
import ChatWorkspace from './components/ChatWorkspace.vue'
import MemoryWorkspace from './components/MemoryWorkspace.vue'
import SettingsWorkspace from './components/SettingsWorkspace.vue'
import { useChat } from './composables/useChat'
import { preferences } from './composables/usePreferences'
import { useThemeReveal } from './composables/useThemeReveal'
import { createThemeSound } from './services/themeSound'
import { ApiError, api, errorText } from './services/api'
import type { Conversation, Notice, Page } from './types'

const page = ref<Page>('chat')
const sidebarOpen = ref(false)
const conversations = ref<Conversation[]>([])
const listLoading = ref(false)
const listError = ref('')
const listPage = ref(0)
const listMore = ref(false)
const connected = ref(false)
let listController: AbortController | null = null
const notices = ref<Notice[]>([])
let noticeId = 0
const noticeTimers = new Set<ReturnType<typeof setTimeout>>()
function notify(message: string, kind: Notice['kind'] = 'info') {
  const id = ++noticeId
  notices.value.push({ id, message, kind })
  const timer = setTimeout(() => { notices.value = notices.value.filter(notice => notice.id !== id); noticeTimers.delete(timer) }, kind === 'error' ? 9000 : 5000)
  noticeTimers.add(timer)
}
const chat = useChat(notify)
const { activeId, messages, draft, loading, loadError, loadingOlder, generating, current } = chat
const shell = ref<HTMLElement>()
const themeSound = createThemeSound()
watch([() => preferences.themeSound, () => preferences.soundVolume], ([enabled, volume]) => themeSound.setVolume(enabled ? volume : 0), { immediate: true, flush: 'sync' })
const { changeTheme } = useThemeReveal(shell, {
  getTheme: () => preferences.theme,
  onThemeChange: theme => { preferences.theme = theme },
  shouldSkip: () => generating.value || loading.value || loadingOlder.value || listLoading.value,
  sound: themeSound,
})
function previewThemeSound() {
  if (!themeSound.preview(preferences.theme)) notify('当前浏览器暂时无法播放音效，请检查声音权限。')
}
const title = computed(() => activeId.value === null ? '临时对话' : conversations.value.find(item => item.id === activeId.value)?.title || '保存会话')
const pageTitle = computed(() => page.value === 'chat' ? title.value : page.value === 'memories' ? '关于你的记忆' : '偏好设置')
const currentHere = computed(() => !!current.value && current.value.conversationId === activeId.value)
const createDialog = ref(false)
const newTitle = ref('')
const createError = ref('')
const deleting = ref<Conversation | null>(null)
const deleteError = ref('')
const busy = ref(false)

async function loadConversations(more = false) {
  if (more && (listLoading.value || !listMore.value)) return
  listController?.abort()
  const controller = new AbortController()
  listController = controller
  listLoading.value = true
  listError.value = ''
  const nextPage = more ? listPage.value + 1 : 0
  if (!more) { listPage.value = 0; listMore.value = false }
  try {
    const result = await api.conversations(nextPage, 20, controller.signal)
    if (controller.signal.aborted) return
    const old = more ? conversations.value : []
    const ids = new Set(old.map(item => item.id))
    conversations.value = [...old, ...result.filter(item => !ids.has(item.id))]
    listPage.value = nextPage
    listMore.value = result.length === 20
    connected.value = true
  } catch (error) {
    if (!controller.signal.aborted) { listError.value = errorText(error); connected.value = false }
  } finally {
    if (listController === controller) listLoading.value = false
  }
}
function navigate(target: Page) { page.value = target; sidebarOpen.value = false; location.hash = target }
function select(id: number | null) { navigate('chat'); void chat.select(id) }
function openCreate() { newTitle.value = ''; createError.value = ''; createDialog.value = true; sidebarOpen.value = false }
async function create() {
  const name = newTitle.value.trim()
  if (!name || busy.value) return
  busy.value = true
  try {
    const conversation = await api.createConversation(name)
    conversations.value.unshift(conversation)
    connected.value = true
    createDialog.value = false
    select(conversation.id)
    notify('新会话已创建。', 'success')
    // 页码分页的偏移随增删变化，重新读取第一页，并丢弃旧列表请求。
    void loadConversations()
  } catch (error) { createError.value = errorText(error) }
  finally { busy.value = false }
}
function askDelete(conversation: Conversation) {
  if (current.value?.conversationId === conversation.id) { notify('请先停止这段会话的生成，再删除。', 'error'); return }
  deleteError.value = ''
  deleting.value = conversation
}
async function remove() {
  if (!deleting.value || busy.value) return
  deleteError.value = ''
  busy.value = true
  const id = deleting.value.id
  try {
    await api.deleteConversation(id)
    conversations.value = conversations.value.filter(item => item.id !== id)
    chat.forget(id)
    if (activeId.value === id) select(null)
    deleting.value = null
    notify('会话已删除。', 'success')
    void loadConversations()
  } catch (error) {
    deleteError.value = error instanceof ApiError && error.status === 409
      ? '这段会话正在生成回复，请先停止生成后再删除。'
      : errorText(error)
  }
  finally { busy.value = false }
}
function hashChanged() { const target = location.hash.slice(1); if (['chat', 'memories', 'settings'].includes(target)) page.value = target as Page }
function beforeUnload(event: BeforeUnloadEvent) { if (generating.value) { event.preventDefault() } }
onMounted(() => { hashChanged(); void loadConversations(); window.addEventListener('hashchange', hashChanged); window.addEventListener('pagehide', chat.leavePage); window.addEventListener('beforeunload', beforeUnload) })
onBeforeUnmount(() => { listController?.abort(); window.removeEventListener('hashchange', hashChanged); window.removeEventListener('pagehide', chat.leavePage); window.removeEventListener('beforeunload', beforeUnload); noticeTimers.forEach(clearTimeout); chat.leavePage(); themeSound.dispose() })
</script>

<template>
  <div ref="shell" class="app-shell" :class="{ 'ambient-paused': !preferences.ambientMotion }">
    <div class="ambient-canvas" aria-hidden="true"><i class="ambient-orb clay"></i><i class="ambient-orb sage"></i><i class="ambient-orb sand"></i><div class="paper-grain"></div></div>
    <Sidebar :page="page" :active-id="activeId" :conversations="conversations" :loading="listLoading" :error="listError" :more="listMore" :open="sidebarOpen" :generating="generating" :service-connected="connected" @navigate="navigate" @select="select" @create="openCreate" @delete="askDelete" @load-more="loadConversations(true)" @retry="loadConversations()" @close="sidebarOpen = false" />
    <main class="main-panel">
      <header class="topbar"><button class="icon-button mobile-menu" aria-label="打开导航" @click="sidebarOpen = !sidebarOpen"><AppIcon name="menu" /></button><div class="breadcrumbs"><span>陪伴空间</span><AppIcon name="chevron" :size="13" /><strong>{{ pageTitle }}</strong></div><div class="topbar-actions"><button v-if="generating && (page !== 'chat' || !currentHere)" class="generation-pill" @click="select(current!.conversationId)"><span class="spinner small"></span>返回生成中的对话</button><span class="local-badge"><AppIcon name="shield" :size="13" />本地空间</span><button class="icon-button theme-button" data-theme-trigger :aria-label="preferences.theme === 'light' ? '切换夜读模式' : '切换暖纸模式'" @click="changeTheme(preferences.theme === 'light' ? 'dark' : 'light', $event)"><AppIcon :name="preferences.theme === 'light' ? 'moon' : 'sun'" :size="18" /></button><button v-if="page === 'chat' && activeId !== null" class="icon-button" :disabled="currentHere" aria-label="刷新当前会话历史" @click="chat.select(activeId, true)"><AppIcon name="refresh" :size="17" /></button></div></header>
      <div class="notice-region" aria-live="polite"><div class="toast-stack"><div v-for="notice in notices" :key="notice.id" class="toast" :class="notice.kind" :role="notice.kind === 'error' ? 'alert' : 'status'"><AppIcon :name="notice.kind === 'success' ? 'check' : 'info'" :size="17" /><span>{{ notice.message }}</span><button class="icon-button" aria-label="关闭提示" @click="notices = notices.filter(item => item.id !== notice.id)"><AppIcon name="close" :size="14" /></button></div></div></div>
      <ChatWorkspace v-show="page === 'chat'" v-model:draft="draft" :messages="messages" :active-id="activeId" :title="title" :loading="loading" :load-error="loadError" :has-older="activeId !== null && !!chat.hasOlder[String(activeId)]" :loading-older="loadingOlder" :load-older="chat.older" :generating="generating" :current-here="currentHere" :stopping="!!current?.stopping" @send="chat.send" @stop="chat.stop" @refresh="chat.select(activeId, true)" @create="openCreate" @clear="chat.clearTemporary" @copy-error="notify('浏览器未允许复制，请手动选择文字。', 'error')" />
      <MemoryWorkspace v-if="page === 'memories'" @notify="notify" />
      <SettingsWorkspace v-if="page === 'settings'" @notify="notify" @theme="changeTheme" @preview-sound="previewThemeSound" />
    </main>
    <AppDialog v-if="createDialog" title="开启一段新对话" :busy="busy" @close="createDialog = false"><form class="dialog-form" @submit.prevent="create"><p class="dialog-description">给这段对话起个名字，之后可以随时回来接着聊。</p><label>会话名称<input v-model="newTitle" required autofocus maxlength="100" placeholder="例如：最近的想法、学习与计划" /></label><p class="field-hint">会话用于保存消息；回复是否保存以服务端确认为准，目前暂不携带历史上下文。</p><p v-if="createError" class="form-error" role="alert">{{ createError }}</p><footer class="dialog-actions"><button class="button secondary" type="button" :disabled="busy" @click="createDialog = false">取消</button><button class="button primary" :disabled="busy || !newTitle.trim()">{{ busy ? '创建中…' : '创建会话' }}<AppIcon name="right" :size="16" /></button></footer></form></AppDialog>
    <AppDialog v-if="deleting" title="删除这段对话？" :busy="busy" @close="deleting = null"><div class="dialog-form"><p class="dialog-description">“{{ deleting.title }}”及其消息将被删除。按照 V1.0 的删除约定，由这段对话支持的记忆也应失效，未执行的相关任务应取消。此操作不可撤销。</p><p v-if="deleteError" class="form-error" role="alert">{{ deleteError }}</p><footer class="dialog-actions"><button class="button secondary" :disabled="busy" @click="deleting = null">保留对话</button><button class="button danger" :disabled="busy" @click="remove">{{ busy ? '删除中…' : '确认删除' }}</button></footer></div></AppDialog>
  </div>
</template>
