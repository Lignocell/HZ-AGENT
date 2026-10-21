import assert from 'node:assert/strict'
import { test } from 'node:test'
import { parseEvent, readStream } from '../src/services/stream.ts'

function response(chunks: string[] | Uint8Array[]) {
  const encoder = new TextEncoder()
  return new Response(new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(typeof chunk === 'string' ? encoder.encode(chunk) : chunk)
      controller.close()
    },
  }), { headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } })
}

test('SSE 保留字符串空格并处理多行 data 与心跳', () => {
  assert.equal(parseEvent(': heartbeat'), null)
  assert.deepEqual(parseEvent('event: delta\r\ndata: {"content":\r\ndata: "  你好  "}'), { event: 'delta', data: { content: '  你好  ' } })
  assert.deepEqual(parseEvent('data:"旧接口片段"'), { event: 'message', data: '旧接口片段' })
})

test('中文 UTF-8 与 CRLF 分隔符跨字节分片仍然正确', async () => {
  const bytes = new TextEncoder().encode(': ping\r\n\r\nevent: delta\r\ndata: {"content":"你好🌿"}\r\n\r\nevent: done\r\ndata: {"status":"completed"}\r\n\r\n')
  const events: unknown[] = []
  await readStream(response(Array.from(bytes, byte => new Uint8Array([byte]))), event => { events.push(event) })
  assert.deepEqual(events, [{ event: 'delta', data: { content: '你好🌿' } }, { event: 'done', data: { status: 'completed' } }])
})

test('终态可以立即停止读取，迟到片段不覆盖终态', async () => {
  const names: string[] = []
  await readStream(response(['event: done\ndata: null\n\ndata: "迟到的文字"\n\n']), event => { names.push(event.event); return false })
  assert.deepEqual(names, ['done'])
})

test('EOF 不会把没有空行分隔的 done 误判为完成', async () => {
  const events: unknown[] = []
  await readStream(response(['data: "部分文字"\n\nevent: done\ndata: null']), event => { events.push(event) })
  assert.deepEqual(events, [{ event: 'message', data: '部分文字' }])
})

test('非法 JSON 和非 SSE 响应进入明确失败路径', async () => {
  await assert.rejects(readStream(response(['data: broken\n\n']), () => {}), /格式不正确/)
  await assert.rejects(readStream(new Response('not SSE'), () => {}), /SSE/)
})

test('正确 SSE 正文但缺少响应 Content-Type 时也必须拒绝', async () => {
  const body = new ReadableStream({ start(controller) {
    controller.enqueue(new TextEncoder().encode('event:done\ndata:null\n\n'))
    controller.close()
  } })
  const missingType = new Response(body)
  assert.equal(missingType.headers.get('content-type'), null)
  await assert.rejects(readStream(missingType, () => assert.fail('不应解析事件')), /SSE/)
})
