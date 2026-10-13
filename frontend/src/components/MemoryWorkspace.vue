<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api, errorText, missingEndpoint } from '../services/api'
import type { Memory, MemoryInput, MemoryStatus, MemoryType, MemoryTask } from '../types'
import AppIcon from './AppIcon.vue'
import AppDialog from './AppDialog.vue'

const emit = defineEmits<{ notify: [message: string, kind?: 'info' | 'error' | 'success'] }>()
const memories = ref<Memory[]>([])
const loaded = ref(false)
const loading = ref(false)
const error = ref('')
const unavailable = ref(false)
const tab = ref<'active' | 'pending' | 'history'>('active')
const query = ref('')
const type = ref<'all' | MemoryType>('all')
const editing = ref<Memory | null | undefined>(undefined)
const inspecting = ref<Memory | null>(null)
const deleting = ref<Memory | null>(null)
const busy = ref(false)
const formError = ref('')
const tasks = ref<MemoryTask[]>([])
const taskError = ref('')
const tasksExpanded = ref(false)
let taskLoading = false
let timer: ReturnType<typeof setInterval> | undefined
const form = ref<MemoryInput>({ type: 'profile', memoryKey: 'profile.name', memoryValue: '', content: '' })
const types: Record<MemoryType, string> = { profile: '个人画像', preference: '习惯偏好', event: '经历与目标' }
const statuses: Record<MemoryStatus, string> = { active: '当前有效', pending: '等待确认', superseded: '已被替代', deleted: '已删除' }
const fields: Record<string, string> = { 'profile.name': '如何称呼你', 'profile.occupation': '职业 / 身份', 'preference.reply_style': '回答风格', 'preference.beverage': '饮品偏好' }
const fieldOptions = computed(() => Object.entries(fields).filter(([key]) => key.startsWith(`${form.value.type}.`)))
const filtered = computed(() => memories.value.filter(memory => {
  const matchTab = tab.value === 'history' ? ['superseded', 'deleted'].includes(memory.status) : memory.status === tab.value
  return matchTab && (type.value === 'all' || memory.type === type.value) && `${memory.content} ${memory.memoryKey || ''} ${memory.memoryValue || ''}`.toLowerCase().includes(query.value.trim().toLowerCase())
}))
const counts = computed(() => ({ active: memories.value.filter(memory => memory.status === 'active').length, pending: memories.value.filter(memory => memory.status === 'pending').length, history: memories.value.filter(memory => ['superseded', 'deleted'].includes(memory.status)).length }))
const date = (value: string) => new Date(value).toLocaleDateString('zh-CN', { year: 'numeric', month: 'short', day: 'numeric' })

async function load() {
  loading.value = true
  error.value = ''
  try { memories.value = await api.memories(); loaded.value = true; unavailable.value = false; void loadTasks() }
  catch (cause) { loaded.value = false; unavailable.value = missingEndpoint(cause); error.value = unavailable.value ? '记忆接口尚未接入。接入后，你可以在这里查看、修正和管理长期记忆。' : errorText(cause) }
  finally { loading.value = false }
}
async function loadTasks() {
  if (taskLoading) return
  taskLoading = true
  try { tasks.value = await api.memoryTasks(); taskError.value = '' }
  catch (cause) { taskError.value = missingEndpoint(cause) ? '后台任务状态接口尚未接入。' : errorText(cause) }
  finally { taskLoading = false }
}
function openEdit(memory: Memory | null = null) {
  editing.value = memory
  formError.value = ''
  form.value = memory ? { type: memory.type, memoryKey: memory.memoryKey || null, memoryValue: memory.memoryValue || null, content: memory.content } : { type: 'profile', memoryKey: 'profile.name', memoryValue: '', content: '' }
}
function changeType() { form.value.memoryKey = form.value.type === 'event' ? null : Object.keys(fields).find(key => key.startsWith(`${form.value.type}.`)) || null; form.value.memoryValue = form.value.type === 'event' ? null : ''; form.value.content = '' }
async function save() {
  const input: MemoryInput = form.value.type === 'event'
    ? { ...form.value, memoryKey: null, memoryValue: null, content: form.value.content.trim() }
    : { ...form.value, memoryValue: form.value.memoryValue?.trim() || '', content: `${fields[form.value.memoryKey || ''] || form.value.memoryKey}：${form.value.memoryValue?.trim() || ''}` }
  if (!input.content || (input.type !== 'event' && !input.memoryValue)) { formError.value = '请填写记忆内容。'; return }
  busy.value = true
  try {
    if (editing.value) await api.updateMemory(editing.value.id, input, editing.value.version)
    else await api.addMemory(input)
    editing.value = undefined
    emit('notify', '记忆已保存。', 'success')
    await load()
  } catch (cause) { formError.value = missingEndpoint(cause) ? '记忆写入接口尚未接入，本次内容没有保存。' : errorText(cause) }
  finally { busy.value = false }
}
async function remove() {
  if (!deleting.value) return
  busy.value = true
  try { await api.deleteMemory(deleting.value.id); deleting.value = null; emit('notify', '记忆已删除，不再用于后续对话。', 'success'); await load() }
  catch (cause) { emit('notify', errorText(cause), 'error') }
  finally { busy.value = false }
}
async function resolve(memory: Memory, accept: boolean) {
  busy.value = true
  try { await api.resolveMemory(memory.id, memory.version, accept ? 'active' : 'deleted'); emit('notify', accept ? '已确认这条记忆。' : '已忽略这条候选。', 'success'); await load() }
  catch (cause) { emit('notify', errorText(cause), 'error') }
  finally { busy.value = false }
}
onMounted(() => {
  void load()
  timer = setInterval(() => { if (loaded.value && !taskError.value && !document.hidden) void loadTasks() }, 5000)
})
onBeforeUnmount(() => { if (timer) clearInterval(timer) })
</script>

<template>
  <section class="page-workspace memory-workspace">
    <header class="page-heading"><div><p class="eyebrow">A FEW THINGS ABOUT YOU</p><h1>让重要的事，被记住。</h1><p>记忆不是一份永久标签。你可以随时查看、修改，也可以让它被忘记。</p></div><button class="button primary" @click="openEdit()"><AppIcon name="plus" :size="17" />添加一条记忆</button></header>
    <div class="memory-overview"><div class="overview-intro"><span class="overview-icon"><AppIcon name="leaf" :size="25" /></span><div><strong>慢慢认识你</strong><span>只保留明确、有来源的信息</span></div></div><div v-for="(label, name) in { active: '有效记忆', pending: '待确认', history: '历史记录' }" :key="name" class="overview-stat"><strong>{{ loaded ? counts[name] : '—' }}</strong><span>{{ label }}</span></div></div>
    <div class="memory-controls"><div class="tabs" role="tablist" aria-label="记忆状态"><button v-for="(label, name) in { active: '当前记忆', pending: '等待确认', history: '变更历史' }" :key="name" role="tab" :aria-selected="tab === name" :class="{ selected: tab === name }" @click="tab = name">{{ label }}<span v-if="loaded && counts[name]">{{ counts[name] }}</span></button></div><button class="icon-button" :disabled="loading" aria-label="刷新记忆" @click="load"><AppIcon name="refresh" :size="17" /></button></div>
    <div class="memory-filter-row"><label class="search-field"><AppIcon name="search" :size="17" /><input v-model="query" placeholder="搜索记忆内容" aria-label="搜索记忆内容" /></label><select v-model="type" aria-label="记忆类型"><option value="all">全部类型</option><option v-for="(label, value) in types" :key="value" :value="value">{{ label }}</option></select></div>
    <div v-if="loading" class="empty-state"><span class="spinner"></span><p>正在整理关于你的记忆…</p></div>
    <div v-else-if="error" class="empty-state"><div class="empty-illustration"><AppIcon name="book" :size="40" /><span></span></div><h2>{{ unavailable ? '记忆空间，已经准备好' : '暂时无法读取记忆' }}</h2><p>{{ error }}</p><button class="button secondary" @click="load"><AppIcon name="refresh" :size="15" />重新连接</button><span class="empty-caption">数据以服务端为准，页面不会生成示例记忆。</span></div>
    <div v-else-if="!filtered.length" class="empty-state"><div class="empty-illustration"><AppIcon :name="tab === 'pending' ? 'check' : 'memory'" :size="40" /><span></span></div><h2>{{ query || type !== 'all' ? '没有找到匹配的记忆' : tab === 'pending' ? '暂时没有需要确认的事' : tab === 'history' ? '还没有变更记录' : '从一件值得记住的小事开始' }}</h2><p>{{ tab === 'pending' ? '不确定或有冲突的信息会放在这里，由你决定是否保留。' : '一个称呼，一种偏好，或者一个正在努力实现的目标。' }}</p><button v-if="tab === 'active' && !query" class="button secondary" @click="openEdit()"><AppIcon name="plus" :size="15" />手动添加记忆</button></div>
    <div v-else class="memory-grid"><article v-for="memory in filtered" :key="memory.id" class="memory-card"><div class="memory-card-heading"><span class="memory-type"><AppIcon :name="memory.type === 'profile' ? 'spark' : memory.type === 'preference' ? 'leaf' : 'book'" :size="14" />{{ types[memory.type] }}</span><span v-if="memory.status !== 'active'" class="small-tag">{{ statuses[memory.status] }}</span><button v-if="memory.status === 'active' || memory.status === 'pending'" class="icon-button" :disabled="busy" aria-label="编辑记忆" @click="openEdit(memory)"><AppIcon name="edit" :size="15" /></button></div><h3>{{ fields[memory.memoryKey || ''] || (memory.type === 'event' ? '经历与目标' : memory.memoryKey) }}</h3><p>{{ memory.memoryValue || memory.content }}</p><footer><button class="text-button memory-source" @click="inspecting = memory"><AppIcon :name="memory.origin === 'manual' ? 'edit' : 'chat'" :size="13" />{{ memory.origin === 'manual' ? '手动记录' : '来自对话' }}<AppIcon name="chevron" :size="12" /></button><span>{{ date(memory.updatedAt) }}</span><button v-if="memory.status === 'active' || memory.status === 'pending'" class="icon-button" :disabled="busy" aria-label="删除记忆" @click="deleting = memory"><AppIcon name="trash" :size="14" /></button></footer><div v-if="memory.status === 'pending'" class="memory-resolution"><button class="button secondary" :disabled="busy" @click="resolve(memory, false)">忽略</button><button class="button primary" :disabled="busy" @click="resolve(memory, true)">确认保留</button></div></article></div>
    <div v-if="loaded" class="memory-task-panel"><button class="task-heading" :aria-expanded="tasksExpanded" @click="tasksExpanded = !tasksExpanded"><AppIcon name="clock" :size="16" /><span>最近的后台活动</span><span v-if="tasks.some(task => task.status === 'running')" class="task-status">记忆处理中</span><span v-else-if="tasks.some(task => task.status === 'failed')" class="task-status warning">有任务失败</span><AppIcon name="down" :size="14" /></button><div v-if="tasksExpanded" class="task-content"><p v-if="taskError">{{ taskError }}<button class="text-button" @click="loadTasks">重新查询</button></p><p v-else-if="!tasks.length">没有查询到最近的任务记录。</p><div v-for="task in tasks" :key="task.id" class="task-row"><span>{{ ({ extraction: '记忆抽取', index_upsert: '更新索引', index_delete: '删除索引', index_rebuild: '重建索引' })[task.type] }} <small>#{{ task.id }}</small></span><span :class="{ warning: task.status === 'failed' }">{{ ({ pending: '等待处理', running: '处理中', succeeded: '已完成', failed: '失败', cancelled: '已取消' })[task.status] }}<small v-if="task.lastErrorCode"> · {{ task.lastErrorCode }}</small></span></div></div></div>
    <div class="memory-boundary-note"><AppIcon name="info" :size="16" /><p>记忆可跨会话使用。删除来源会话时，由其中消息支持的记忆也会失效；后续新消息建立的记忆不受影响。聊天完成与记忆抽取完成是两个独立状态。</p></div>
    <AppDialog v-if="editing !== undefined" :title="editing ? '修正这条记忆' : '记下一件重要的事'" :busy="busy" @close="editing = undefined"><form class="dialog-form" @submit.prevent="save"><p class="dialog-description">手动录入的内容会标记为你亲自记录，不会伪造对话来源。</p><label>记忆类型<select v-model="form.type" :disabled="!!editing" @change="changeType"><option v-for="(label, value) in types" :key="value" :value="value">{{ label }}</option></select></label><label v-if="form.type !== 'event'">记忆字段<select v-model="form.memoryKey" :disabled="!!editing"><option v-for="[value, label] in fieldOptions" :key="value" :value="value">{{ label }}</option></select></label><label v-if="form.type !== 'event'">内容<input v-model="form.memoryValue" required maxlength="300" placeholder="例如：希望回答简洁，但讲清设计原因" /></label><label v-else>经历或目标<textarea v-model="form.content" required maxlength="500" rows="4" placeholder="用一小段话记录你希望记住的事情"></textarea></label><p v-if="formError" class="form-error" role="alert">{{ formError }}</p><footer class="dialog-actions"><button class="button secondary" type="button" :disabled="busy" @click="editing = undefined">取消</button><button class="button primary" :disabled="busy">{{ busy ? '保存中…' : '保存记忆' }}</button></footer></form></AppDialog>
    <AppDialog v-if="deleting" title="让这条记忆被忘记？" :busy="busy" @close="deleting = null"><div class="dialog-form"><p class="dialog-description">删除后，这条记忆将不再用于后续对话。同一来源的任务重试不会恢复它；未来新的明确陈述可以形成新的记忆。</p><blockquote>{{ deleting.memoryValue || deleting.content }}</blockquote><footer class="dialog-actions"><button class="button secondary" :disabled="busy" @click="deleting = null">保留</button><button class="button danger" :disabled="busy" @click="remove">{{ busy ? '删除中…' : '删除记忆' }}</button></footer></div></AppDialog>
    <AppDialog v-if="inspecting" title="记忆的来源" @close="inspecting = null"><div class="dialog-form"><p class="dialog-description">{{ inspecting.origin === 'manual' ? '这条记忆由你手动录入。' : '这条记忆从你明确陈述的消息中提取。' }}</p><blockquote>{{ inspecting.evidence || inspecting.content }}</blockquote><dl class="source-details"><div><dt>状态</dt><dd>{{ statuses[inspecting.status] }}</dd></div><div><dt>版本</dt><dd>v{{ inspecting.version }}</dd></div><div><dt>来源消息</dt><dd>{{ inspecting.sourceMessageId ? `#${inspecting.sourceMessageId}` : '手动录入，无来源消息' }}</dd></div><div><dt>创建时间</dt><dd>{{ date(inspecting.createdAt) }}</dd></div></dl><footer class="dialog-actions"><button class="button primary" @click="inspecting = null">知道了</button></footer></div></AppDialog>
  </section>
</template>
