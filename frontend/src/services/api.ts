import type { ChatMessage, Conversation, Memory, MemoryInput, MemoryTask } from '../types'

export class ApiError extends Error {
  status: number
  code?: string
  saved?: boolean | null

  constructor(message: string, status = 0, code?: string, saved?: boolean | null) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.saved = saved
  }
}

export async function responseError(response: Response): Promise<ApiError> {
  let message = response.status === 429 ? '模型正在忙，请稍后再试。' : response.status >= 500 ? `服务暂时不可用（${response.status}），请检查 Java 服务。` : `请求失败（${response.status}）`
  let code: string | undefined
  let saved: boolean | null | undefined
  try {
    const data = await response.json()
    if (data !== null && typeof data === 'object') {
      const detail = data.message || data.detail || data.error
      if (typeof detail === 'string' && detail.length < 400) message = detail
      const errorCode = data.code || data.errorCode
      if (typeof errorCode === 'string') code = errorCode
      if (typeof data.saved === 'boolean' || data.saved === null) saved = data.saved
    }
  } catch { /* 非 JSON 错误仅显示状态码，不把 HTML 或堆栈送进页面。 */ }
  return new ApiError(message, response.status, code, saved)
}

export async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const timeout = AbortSignal.timeout(12_000)
  const signal = options.signal ? AbortSignal.any([options.signal, timeout]) : timeout
  let response: Response
  try {
    response = await fetch(`/api${path}`, {
      ...options,
      signal,
      headers: { Accept: 'application/json', ...(options.body ? { 'Content-Type': 'application/json' } : {}), ...options.headers },
    })
  } catch (error) {
    if (options.signal?.aborted) throw error
    throw new ApiError(timeout.aborted ? '服务响应超时，请稍后重试。' : '暂时无法连接 Java 服务，请检查服务是否已启动。')
  }
  if (!response.ok) throw await responseError(response)
  if (response.status === 204) return undefined as T
  try {
    return await response.json() as T
  } catch {
    throw new ApiError('服务返回了无法识别的数据。', response.status, 'INVALID_RESPONSE')
  }
}

export const api = {
  conversations: (page = 0, size = 20, signal?: AbortSignal) => request<Conversation[]>(`/conversations?page=${page}&size=${size}`, { signal }),
  createConversation: (title: string) => request<Conversation>('/conversations', { method: 'POST', body: JSON.stringify({ title }) }),
  deleteConversation: (id: number) => request<void>(`/conversations/${id}`, { method: 'DELETE' }),
  messages: (id: number, beforeSequence?: number, signal?: AbortSignal) => request<ChatMessage[]>(`/conversations/${id}/messages?limit=20${beforeSequence === undefined ? '' : `&beforeSequence=${beforeSequence}`}`, { signal }),
  cancel: (id: number, requestId: string) => request<{ status?: string } | undefined>(`/conversations/${id}/generations/${encodeURIComponent(requestId)}/cancel`, { method: 'POST' }),
  memories: (signal?: AbortSignal) => request<Memory[]>('/memories', { signal }),
  memoryTasks: () => request<MemoryTask[]>('/memories/tasks?limit=10'),
  addMemory: (input: MemoryInput) => request<Memory>('/memories', { method: 'POST', body: JSON.stringify(input) }),
  updateMemory: (id: number, input: MemoryInput, version: number) => request<Memory>(`/memories/${id}`, { method: 'PATCH', body: JSON.stringify({ ...input, version }) }),
  resolveMemory: (id: number, version: number, status: 'active' | 'deleted') => request<Memory>(`/memories/${id}`, { method: 'PATCH', body: JSON.stringify({ version, status }) }),
  deleteMemory: (id: number) => request<void>(`/memories/${id}`, { method: 'DELETE' }),
  settings: () => request<{ autoExtraction: boolean }>('/settings/memory'),
  setAutoExtraction: (autoExtraction: boolean) => request<{ autoExtraction: boolean }>('/settings/memory', { method: 'PATCH', body: JSON.stringify({ autoExtraction }) }),
  rebuildIndex: () => request<{ taskId: number }>('/memories/index/rebuild', { method: 'POST' }),
}

export function errorText(error: unknown): string {
  return error instanceof Error ? error.message : '操作失败，请稍后重试。'
}

export function missingEndpoint(error: unknown): boolean {
  return error instanceof ApiError && [404, 405, 501].includes(error.status)
}
