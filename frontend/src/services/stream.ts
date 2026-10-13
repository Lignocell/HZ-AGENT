export interface StreamEvent {
  event: string
  data: unknown
}

export function parseEvent(block: string): StreamEvent | null {
  let event = 'message'
  const data: string[] = []
  for (const line of block.split(/\r\n|\r|\n/)) {
    if (line.startsWith(':')) continue
    const colon = line.indexOf(':')
    const field = colon < 0 ? line : line.slice(0, colon)
    let value = colon < 0 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)
    if (field === 'event') event = value
    if (field === 'data') data.push(value)
  }
  if (!data.length) return null
  try {
    return { event, data: JSON.parse(data.join('\n')) }
  } catch {
    throw new Error('流式响应格式不正确，已收到的文字会保留。')
  }
}

// POST + fetch 读取 SSE：支持 UTF-8/CRLF 跨网络分片，多行 data、注释心跳及有界缓冲。
export async function readStream(response: Response, onEvent: (event: StreamEvent) => boolean | void): Promise<void> {
  if (!response.headers.get('content-type')?.includes('text/event-stream')) throw new Error('服务没有返回 SSE 流式响应。')
  if (!response.body) throw new Error('浏览器无法读取流式响应。')
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let ended = false
  try {
    while (!ended) {
      const { value, done } = await reader.read()
      buffer += decoder.decode(value, { stream: !done })
      if (buffer.length > 1_048_576) throw new Error('单个流式事件过大，已停止读取。')
      let boundary: RegExpExecArray | null
      while ((boundary = /\r\n\r\n|\n\n|\r\r/.exec(buffer))) {
        const block = buffer.slice(0, boundary.index)
        buffer = buffer.slice(boundary.index + boundary[0].length)
        const event = parseEvent(block)
        if (event && onEvent(event) === false) {
          ended = true
          break
        }
      }
      // 没有空行分隔的残余事件不是完整 SSE 事件，不能把 EOF 当成 done。
      if (done) break
    }
  } finally {
    try { await reader.cancel() } catch { /* 已断开的流无需再次清理。 */ }
    reader.releaseLock()
  }
}
