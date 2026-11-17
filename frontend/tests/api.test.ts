import assert from 'node:assert/strict'
import { test } from 'node:test'
import { api, responseError } from '../src/services/api.ts'

test('来源查询按记忆ID请求，返回已有的会话结构', async () => {
  const originalFetch = globalThis.fetch
  let requestedPath = ''
  const conversation = { id: 5, title: '学习与计划', createdAt: '2026-11-17T00:00:00Z', updatedAt: '2026-11-17T00:00:00Z' }
  globalThis.fetch = async input => {
    requestedPath = String(input)
    return Response.json(conversation)
  }
  try {
    assert.deepEqual(await api.memorySource(27), conversation)
    assert.equal(requestedPath, '/api/memories/27/source')
  } finally {
    globalThis.fetch = originalFetch
  }
})

for (const saved of [true, false, null]) {
  test(`HTTP 错误保留业务错误码及 saved=${saved}`, async () => {
    const error = await responseError(Response.json({
      requestId: 'test-request', code: 'PERSISTENCE_FAILED', message: '请刷新历史确认结果', saved,
    }, { status: 503 }))
    assert.equal(error.status, 503)
    assert.equal(error.code, 'PERSISTENCE_FAILED')
    assert.equal(error.message, '请刷新历史确认结果')
    assert.equal(error.saved, saved)
  })
}

test('缺少或非法 saved 不会被误判为明确保存结果', async () => {
  for (const body of [{ message: '失败' }, { message: '失败', saved: 'false', code: 123 }]) {
    const error = await responseError(Response.json(body, { status: 409 }))
    assert.equal(error.saved, undefined)
    assert.equal(error.code, undefined)
  }
})

test('兼容旧错误与 Problem Detail，非 JSON 不泄漏 HTML', async () => {
  assert.equal((await responseError(Response.json({ error: '旧错误' }, { status: 400 }))).message, '旧错误')
  assert.equal((await responseError(Response.json({ detail: '详细提示' }, { status: 404 }))).message, '详细提示')
  for (const response of [new Response('<html>内部信息</html>', { status: 502 }), Response.json(null, { status: 500 })]) {
    const error = await responseError(response)
    assert.match(error.message, /服务暂时不可用/)
    assert.equal(error.saved, undefined)
  }
})
