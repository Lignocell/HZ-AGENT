import { computed, reactive, ref } from 'vue'
import { ApiError, api, errorText, missingEndpoint, responseError } from '../services/api'
import { readStream, type StreamEvent } from '../services/stream'
import type { ChatMessage, GenerationStats } from '../types'

interface Generation {
  conversationId: number | null
  requestId: string
  controller: AbortController
  assistant: ChatMessage
  user: ChatMessage
  accepted: boolean
  terminal: boolean
  stopping: boolean
  cancelRequested: boolean
  cancelSubmitted: boolean
  definitelyRejected: boolean
  startedAt: number
}

export function useChat(notify: (message: string, kind?: 'info' | 'error' | 'success') => void) {
  const activeId = ref<number | null>(null)
  const cache = reactive<Record<string, ChatMessage[]>>({ temporary: [] })
  const key = (id: number | null) => id === null ? 'temporary' : String(id)
  const messages = computed(() => cache[key(activeId.value)] || [])
  const draftCache = reactive<Record<string, string>>({})
  const draftVersions = new Map<string, number>()
  function setDraft(id: number | null, value: string) {
    const draftKey = key(id)
    draftCache[draftKey] = value
    draftVersions.set(draftKey, (draftVersions.get(draftKey) || 0) + 1)
  }
  const draft = computed({ get: () => draftCache[key(activeId.value)] || '', set: value => setDraft(activeId.value, value) })
  const hasOlder = reactive<Record<string, boolean>>({})
  const loading = ref(false)
  const loadingOlder = ref(false)
  const loadError = ref('')
  const current = ref<Generation | null>(null)
  const generating = computed(() => current.value !== null)
  let historyController: AbortController | null = null
  let olderController: AbortController | null = null

  function cancelHistoryPagination() {
    olderController?.abort()
    olderController = null
    loadingOlder.value = false
  }

  async function select(id: number | null, refresh = false) {
    historyController?.abort()
    cancelHistoryPagination()
    activeId.value = id
    loadError.value = ''
    loading.value = false
    if (id === null || (!refresh && cache[key(id)])) return
    const controller = new AbortController()
    historyController = controller
    loading.value = true
    try {
      const history = await api.messages(id, undefined, controller.signal)
      if (controller.signal.aborted) return
      const serverIds = new Set(history.map(message => message.id))
      // 已确认入库的终态优先；只有正在接收的回复，以及服务端尚未查到的本地文字需要保留。
      const local = (cache[key(id)] || []).filter(message =>
        (message.status === 'generating' && current.value?.conversationId === id && !current.value.terminal)
        || (['unsaved', 'unknown'].includes(message.saveState || '') && !serverIds.has(message.id)),
      )
      const localIds = new Set(local.map(message => message.id))
      cache[key(id)] = [...history.filter(message => !localIds.has(message.id)).map(message => ({ ...message, saveState: 'saved' as const })), ...local]
      hasOlder[key(id)] = history.length === 20
    } catch (error) {
      if (!controller.signal.aborted) loadError.value = errorText(error)
    } finally {
      if (historyController === controller) loading.value = false
    }
  }

  async function older() {
    const id = activeId.value
    if (id === null || loadingOlder.value || loading.value || !hasOlder[key(id)]) return
    const sequences = (cache[key(id)] || []).flatMap(message => typeof message.sequence === 'number' ? [message.sequence] : [])
    if (!sequences.length) return
    const beforeSequence = Math.min(...sequences)
    const controller = new AbortController()
    olderController = controller
    loadingOlder.value = true
    try {
      const history = await api.messages(id, beforeSequence, controller.signal)
      if (controller.signal.aborted || olderController !== controller) return
      const existing = cache[key(id)]
      if (!existing) return
      const ids = new Set(existing.map(message => message.id))
      const added = history.filter(message => !ids.has(message.id))
      cache[key(id)] = [...added.map(message => ({ ...message, saveState: 'saved' as const })), ...existing]
      // 重复或不推进游标的整页响应也停止自动翻页，避免重复请求。
      hasOlder[key(id)] = history.length === 20 && added.some(message => typeof message.sequence === 'number' && message.sequence < beforeSequence)
    } catch (error) { if (!controller.signal.aborted) notify(errorText(error), 'error') }
    finally {
      if (olderController === controller) { olderController = null; loadingOlder.value = false }
    }
  }

  function processEvent(generation: Generation, event: StreamEvent): boolean | void {
    if (generation.terminal) return false
    const payload = event.data
    const data = payload !== null && typeof payload === 'object' ? payload as Record<string, unknown> : {}
    const type = event.event === 'message' && typeof data.type === 'string' ? data.type : event.event
    if (data.requestId && data.requestId !== generation.requestId) throw new Error('响应的请求编号不匹配，已停止读取。')
    if (type === 'accepted') {
      if (generation.conversationId === null) throw new Error('临时聊天收到了不兼容的入库事件。')
      generation.accepted = true
      if (typeof data.userMessageId === 'number') generation.user.id = data.userMessageId
      if (typeof data.assistantMessageId === 'number') generation.assistant.id = data.assistantMessageId
      generation.user.saveState = 'saved'
      generation.assistant.saveState = 'pending'
    } else if (type === 'delta' || type === 'message') {
      const content = typeof payload === 'string' ? payload : data.content
      if (typeof content !== 'string') throw new Error('回复片段缺少 content 字段。')
      if (generation.conversationId !== null && !generation.accepted) throw new Error('服务在确认入库前发送了回复片段。')
      if (content && generation.assistant.stats?.firstChunkMs === undefined) generation.assistant.stats = { firstChunkMs: performance.now() - generation.startedAt }
      if (generation.assistant.content.length + content.length > 200_000) throw new Error('回复超过页面可接收的长度，已停止读取。')
      generation.assistant.content += content
    } else if (type === 'done') {
      if (generation.conversationId !== null && !generation.accepted) throw new Error('缺少 accepted 入库确认，无法确认回复状态。')
      if (data.status && data.status !== 'completed') throw new Error('完成事件携带了不一致的终态，请查询历史确认结果。')
      generation.terminal = true
      generation.assistant.status = 'completed'
      generation.assistant.saveState = generation.conversationId === null ? 'temporary' : 'saved'
      generation.assistant.stats = {
        ...generation.assistant.stats,
        ...(typeof data.stats === 'object' && data.stats !== null ? data.stats as GenerationStats : {}),
        elapsedMs: performance.now() - generation.startedAt,
      }
      return false
    } else if (type === 'cancelled') {
      generation.terminal = true
      generation.assistant.status = 'cancelled'
      generation.assistant.saveState = generation.conversationId === null ? 'temporary' : data.saved === true ? 'saved' : 'unknown'
      generation.assistant.notice = '生成已取消，部分回复默认不进入后续上下文。'
      return false
    } else if (type === 'error') {
      generation.terminal = true
      generation.assistant.status = 'failed'
      generation.assistant.errorCode = typeof data.code === 'string' ? data.code : undefined
      generation.assistant.saveState = generation.conversationId === null ? 'temporary' : data.saved === true ? 'saved' : data.saved === false ? 'unsaved' : 'unknown'
      generation.assistant.notice = typeof payload === 'string' ? payload : typeof data.message === 'string' ? data.message : '生成失败，已收到的文字会保留。'
      if (!generation.accepted && generation.conversationId !== null) generation.user.saveState = data.saved === false ? 'unsaved' : 'unknown'
      return false
    }
    // 心跳和后续扩展事件不会被误当作文字或完成标志。
  }

  async function submitCancel(generation: Generation) {
    if (generation.conversationId === null || generation.terminal || generation.definitelyRejected || generation.cancelRequested) return
    generation.cancelRequested = true
    try {
      await api.cancel(generation.conversationId, generation.requestId)
      generation.cancelSubmitted = true
    } catch (error) {
      if (generation.stopping && !generation.terminal) notify(`取消请求未确认：${errorText(error)}`, 'error')
    }
  }

  async function send() {
    const text = draft.value.trim()
    if (!text || current.value || loading.value) return
    const id = activeId.value
    const requestId = crypto.randomUUID()
    const temporary = id === null
    const user = reactive<ChatMessage>({ id: `user-${requestId}`, requestId, role: 'user', content: text, status: 'completed', saveState: temporary ? 'temporary' : 'pending', createdAt: new Date().toISOString() })
    const assistant = reactive<ChatMessage>({ id: `assistant-${requestId}`, requestId, role: 'assistant', content: '', status: 'generating', saveState: temporary ? 'temporary' : 'pending', animate: true })
    cache[key(id)] ||= []
    cache[key(id)].push(user, assistant)
    draft.value = ''
    const draftVersion = draftVersions.get(key(id))
    const generation = reactive<Generation>({ conversationId: id, requestId, controller: new AbortController(), user, assistant, accepted: false, terminal: false, stopping: false, cancelRequested: false, cancelSubmitted: false, definitelyRejected: false, startedAt: performance.now() })
    current.value = generation
    // 浏览器上限只约束等待时间，不代表上游已释放名额；真正的截止时间由后端负责。
    const deadline = setTimeout(() => generation.controller.abort('deadline'), 180_000)
    try {
      const response = await fetch(temporary ? '/api/chat/stream' : `/api/conversations/${id}/messages/stream`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
        body: JSON.stringify(temporary ? { message: text } : { requestId, message: text }),
        signal: generation.controller.signal,
      })
      if (!response.ok) {
        const error = await responseError(response)
        // 服务端明确给出的保存结果优先；null 不能被 HTTP 状态推断成“未保存”。
        generation.definitelyRejected = error.saved === false
          || (error.saved === undefined && [400, 404, 405, 409, 413, 422, 429, 501].includes(response.status))
        if (!temporary && missingEndpoint(error) && !error.code) throw new ApiError('会话生成地址不可用，请确认 Java 已重启且该会话仍然存在。', error.status, undefined, error.saved)
        throw error
      }
      await readStream(response, event => processEvent(generation, event))
      if (!generation.terminal) throw new Error('连接已中断，但未收到完成事件。已生成的文字会保留，请查询历史确认保存结果。')
    } catch (error) {
      if (!generation.terminal) {
        const aborted = generation.controller.signal.aborted
        const saved = error instanceof ApiError ? error.saved : undefined
        // 中断网页读取或提交取消请求，都不等于收到了 cancelled 终态。
        assistant.status = generation.stopping || aborted ? 'interrupted' : 'failed'
        assistant.errorCode = error instanceof ApiError ? error.code : undefined
        assistant.saveState = temporary ? 'temporary' : saved === true ? 'saved' : saved === false ? 'unsaved' : saved === null ? 'unknown' : generation.definitelyRejected ? 'unsaved' : 'unknown'
        assistant.notice = generation.stopping
          ? temporary ? '已停止接收回复；旧接口无法确认上游推理是否已停止。' : generation.cancelSubmitted ? '停止请求已提交。请刷新历史确认最终状态与部分回复是否保存。' : '已停止接收，但取消请求未确认成功。请查询历史确认状态。'
          : aborted ? '页面等待已超时，无法确认上游状态。请查询历史后再操作。' : errorText(error)
        if (!generation.accepted && !temporary) user.saveState = assistant.saveState
        // 只恢复发送后未被编辑过的草稿，不能覆盖用户在等待期间写的新内容。
        if (!generation.stopping && (temporary || generation.definitelyRejected) && draftVersions.get(key(id)) === draftVersion) setDraft(id, text)
        // HTTP 错误也可能已明确确认失败回复的保存结果，不再对它提交取消。
        if (saved === true || saved === false) generation.terminal = true
        // 协议错误、无终态 EOF 或超时，也尽力通知服务端终止上游生成。
        void submitCancel(generation)
        generation.controller.abort()
      }
    } finally {
      clearTimeout(deadline)
      assistant.stats = { ...assistant.stats, elapsedMs: performance.now() - generation.startedAt }
      if (current.value === generation) current.value = null
    }
  }

  async function stop() {
    const generation = current.value
    if (!generation || generation.stopping) return
    generation.stopping = true
    await submitCancel(generation)
    if (!generation.terminal) generation.controller.abort()
  }

  function leavePage() {
    historyController?.abort()
    cancelHistoryPagination()
    const generation = current.value
    if (!generation || generation.terminal) return
    if (generation.conversationId !== null) {
      generation.cancelRequested = true
      void fetch(`/api/conversations/${generation.conversationId}/generations/${generation.requestId}/cancel`, { method: 'POST', keepalive: true }).catch(() => {})
    }
    generation.controller.abort()
  }

  function forget(id: number) { if (activeId.value === id) cancelHistoryPagination(); delete cache[key(id)]; delete draftCache[key(id)]; draftVersions.delete(key(id)); delete hasOlder[key(id)] }
  function clearTemporary() { if (current.value?.conversationId === null) return; cache.temporary = []; setDraft(null, '') }
  return { activeId, messages, draft, hasOlder, loading, loadingOlder, loadError, current, generating, select, older, send, stop, leavePage, forget, clearTemporary }
}
