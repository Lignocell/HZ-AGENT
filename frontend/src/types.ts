export type Page = 'chat' | 'memories' | 'settings'
export type MessageStatus = 'generating' | 'completed' | 'cancelled' | 'failed' | 'interrupted'
export type SaveState = 'pending' | 'saved' | 'unsaved' | 'temporary' | 'unknown'

export interface Conversation {
  id: number
  title: string
  createdAt: string
  updatedAt: string
}

export interface ChatMessage {
  id: number | string
  conversationId?: number
  sequence?: number
  requestId?: string
  role: 'user' | 'assistant' | 'system'
  content: string
  status: MessageStatus
  model?: string
  errorCode?: string
  createdAt?: string
  completedAt?: string | null
  saveState?: SaveState
  notice?: string
  stats?: GenerationStats
  // 仅浏览器新生成的回复使用，历史数据不需要此字段，也不发送给后端。
  animate?: boolean
}

export interface GenerationStats {
  firstChunkMs?: number
  elapsedMs?: number
  inputTokens?: number
  outputTokens?: number
  tokensPerSecond?: number
  finishReason?: string
  memoryStatus?: 'pending' | 'running' | 'succeeded' | 'failed' | 'disabled'
  retrievalDegraded?: boolean
}

export type MemoryType = 'profile' | 'preference' | 'event'
export type MemoryStatus = 'active' | 'pending' | 'superseded' | 'deleted'
export interface Memory {
  id: number
  type: MemoryType
  memoryKey?: string | null
  memoryValue?: string | null
  content: string
  origin: 'manual' | 'extracted'
  status: MemoryStatus
  version: number
  sourceMessageId?: number | null
  evidence?: string | null
  createdAt: string
  updatedAt: string
}

export interface MemoryInput {
  type: MemoryType
  memoryKey: string | null
  memoryValue: string | null
  content: string
}

export interface MemoryTask {
  id: number
  type: 'extraction' | 'index_upsert' | 'index_delete' | 'index_rebuild'
  status: 'pending' | 'running' | 'succeeded' | 'failed' | 'cancelled'
  lastErrorCode?: string | null
  updatedAt: string
}

export interface Notice {
  id: number
  message: string
  kind: 'info' | 'error' | 'success'
}
