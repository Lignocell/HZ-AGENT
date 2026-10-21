# V1.0 前端联调契约

本文件将现有 Java DTO、v6.1 已指定的接口以及缺失的前端接口约定放在一起。新增约定需要开发者在后端确认、实现，并同步双方类型；不能把页面存在当成接口已经实现。

## 1. 基本约定

统一前缀 `/api`，固定本地用户由 Java 提供，不发送客户端用户 ID。JSON 字段采用 camelCase，时间用 ISO 8601 UTC，浏览器按本地时区展示。会话与消息 ID 暂按现有 `Long` JSON 数字处理，需保持在 JavaScript 安全整数范围内；如果未来引入超出该范围的 ID，双方一起改为字符串。

现有列表接口返回裸数组，前端使用相同形式。会话 `page` 从 0 开始，`size=20`。消息 `limit=20`，返回升序消息；下一页以已加载最小 `sequence` 作为排他的 `beforeSequence`。不足 20 条时停止翻页，恰好 20 条允许再查一页确认。查询结果按消息 ID 去重；切换会话时中断旧历史读取，流式生成仍更新其原会话缓存。

创建、删除会话成功后重新读取会话列表第一页，重置分页状态并中断旧列表请求，避免页码偏移变化造成遗漏或旧响应覆盖新结果。

HTTP 错误建议统一为 `{ code, message, requestId?, saved? }`，前端兼容现有 `{ error }` 和 Problem Detail 的 `detail`。模型忙约定用 429。网页不会显示服务端 HTML 或堆栈，也不会自动重放请求。业务错误码与 saved 会保留到消息提示与详情中；明确的 saved 优先于 HTTP 状态推断，null 不能推断为未保存。网络中断没有收到入库确认时，保存状态仍可能未知，不能推断一定没有入库。带有业务错误码的 404 保留后端提示，不替换成“接口未接入”。

## 2. 现有会话接口

| 方法与地址 | 请求 | 响应 |
|---|---|---|
| `POST /conversations` | `{ title }`，去除首尾空格，1～100 字符 | 201，`Conversation` |
| `GET /conversations?page=0&size=20` | 分页参数 | `Conversation[]` |
| `GET /conversations/{id}/messages?limit=20&beforeSequence=...` | beforeSequence 可省略 | `Message[]` |
| `DELETE /conversations/{id}` | 无正文 | 204；404 不存在；409 正在生成 |

`Conversation`：`{ id, title, createdAt, updatedAt }`。

当前 `MessageResponse`：`{ id, conversationId, sequence, role, content, status, model, errorCode, createdAt, completedAt }`。`role` 为 user/assistant/system，助手状态为 generating/completed/cancelled/failed/interrupted。建议后续在响应中增加 `requestId`，让历史消息也能关联生成日志与任务。

删除会话的 V1.0 最终语义由服务端实现：消息删除、来源记忆失效、相关未执行任务取消。当前 Java 删除流程只有会话与消息；页面的说明是后续实现约定，不能替代服务端清理。

## 3. 正式会话 SSE（生成入口已接入，待真实联调；取消待实现）

`POST /conversations/{id}/messages/stream`

```json
{ "requestId": "客户端生成的 UUID", "message": "1～2000 字符的文本" }
```

`Content-Type: text/event-stream`。每个事件以空行结束，data 是 JSON。建议固定以下字段：

这是 HTTP **响应头**，不是请求体使用的 `Content-Type: application/json`。当前 Java 使用 `StreamingResponseBody` 直接写正文，须在写出前通过 `HttpServletResponse.setContentType(...)` 显式设置，不能仅依赖映射注解的 produces；前端不会把缺少该类型的响应猜测为 SSE。

```text
event: accepted
data: {"requestId":"...","userMessageId":10,"assistantMessageId":11}

event: delta
data: {"requestId":"...","content":"一段新增文字"}

event: done
data: {"requestId":"...","status":"completed","stats":{"inputTokens":100,"outputTokens":60,"finishReason":"stop"}}

event: cancelled
data: {"requestId":"...","status":"cancelled","saved":true}

event: error
data: {"requestId":"...","code":"PERSISTENCE_FAILED","message":"回复已经生成，但最终保存结果未能确认，请刷新历史核对。","saved":null}
```

`accepted` 必须在实际保存用户消息和助手占位消息之后发送；`done` 必须在完成回复成功保存之后发送。前端拒绝未 accepted 就开始输出的正式流，并且不会把无 done 的 EOF 判为完成。终态到达即停止读取，迟到片段不覆盖它。`saved` 表示助手回复与终态是否成功保存：true 为已确认保存，false 为本次未保存，null 或缺失表示未知。当前 Controller 已实现上述四种生成事件与 HTTP 错误分支，真实数据库和模型链路仍需联调；cancelled 是预留事件，取消接口尚未实现。

`stats` 可省略，其中字段也可缺失：当前 Controller 提供 inputTokens、outputTokens、finishReason，缺失值可能为 null；Token 和模型速度只取后端真实统计。tokensPerSecond、memoryStatus、retrievalDegraded 是后续可选扩展，当前不伪造这些字段。`firstChunkMs` / `elapsedMs` 由前端用 `performance.now()` 自行计算，分别表示从提交到首个非空片段以及从提交到页面收到终态的耗时，不冒充后端持久化或资源清理耗时。`finishReason=length` 可以说明输出达到上限。后续记忆任务状态为 pending/running/succeeded/failed/disabled；done 中的值是生成结束时的快照，后续任务状态在记忆页查询。

`POST /conversations/{id}/generations/{requestId}/cancel`：待实现的幂等请求，可返回 204，或 JSON `{ status }`。停止按钮先发送明确取消请求，然后中断前端读取。取消 HTTP 请求成功只说明请求被接受；没有 SSE 终态时，页面显示“已中断”并提示刷新历史确认状态，只有收到 cancelled 事件才显示“已取消”，不宣称取消清理已经完成。首片段前停止也会发送此请求。页面离开时尽力发送 keepalive 取消请求，再中断读取；卸载页面的请求送达不能得到绝对保证。

单会话请求 ID 幂等、终态条件更新、上游实际取消、数据库事务和 GPU 门禁均由后端保证。浏览器 180 秒等待上限与 12 秒普通 HTTP 超时只是客户端边界，不代替服务端的总截止时间和资源清理。

正式流在等待超时、协议错误或未收到终态就断开时，也会尽力发送明确取消请求；已收到终态或 HTTP 明确拒绝的请求不再取消。取消未确认时仍保留保存状态未知的提示。

## 4. 旧临时 SSE

`POST /chat/stream`，请求 `{ message }`。当前服务端事件格式是 `data:"字符串片段"`、`event:done\ndata:null`、`event:error\ndata:"错误提示"`。只在明确标记“不保存”的临时对话中使用，不把它当成会话内聊天入口。

## 5. 记忆管理（v6.1 给出路径，DTO 与冲突操作在此补充）

`GET /memories` 返回固定用户的有限记忆列表 `Memory[]`。本版客户端按状态/类型过滤和搜索，计数只针对这个列表。若后续记忆规模增大，双方再增加后端分页与全量计数，不用当前数组数量冒充分页接口的总量。

```json
{
  "id": 1,
  "type": "preference",
  "memoryKey": "preference.beverage",
  "memoryValue": "不喝咖啡",
  "content": "饮品偏好：不喝咖啡",
  "origin": "extracted",
  "status": "active",
  "version": 1,
  "sourceMessageId": 8,
  "evidence": "我不喝咖啡",
  "createdAt": "2026-10-13T10:00:00Z",
  "updatedAt": "2026-10-13T10:00:00Z"
}
```

`type`：profile/preference/event；`status`：active/pending/superseded/deleted；`origin`：manual/extracted。event 的 key/value 为 null，content 为短文本。手动录入由服务端设置 manual，来源消息允许 null，不能伪造 evidence。

| 方法与地址 | 请求与行为 |
|---|---|
| `POST /memories` | `{ type, memoryKey, memoryValue, content }`，成功返回创建的 Memory |
| `PATCH /memories/{id}` | 编辑：上述字段 + `version`，成功返回最新 Memory |
| `PATCH /memories/{id}` | 冲突处理：`{ version, status: "active" 或 "deleted" }` |
| `DELETE /memories/{id}` | 204，服务端立即阻止后续注入，并处理同源抽取重试与索引任务 |

首批前端字段按 v6.1：profile.name、profile.occupation、preference.reply_style、preference.beverage。服务端仍独立校验允许字段与长度。编辑或确认遇到旧版本/有效 key 冲突返回 409，页面保留编辑表单及原列表，提示刷新后重新处理。确认 pending 时，服务端在事务中实现有效值约束和历史保留，不能仅改 status 绕过冲突规则。

## 6. v6.1 未明确路径的补充约定（需要后端确认）

| 方法与地址 | 建议响应或请求 |
|---|---|
| `GET /settings/memory` | `{ autoExtraction: boolean }` |
| `PATCH /settings/memory` | 请求与响应均为 `{ autoExtraction: boolean }` |
| `GET /memories/tasks?limit=10` | 最近任务数组，按更新时间倒序 |
| `POST /memories/index/rebuild` | 接受后返回 202，`{ taskId }`，不表示已经完成 |

任务 DTO：`{ id, type, status, lastErrorCode?, updatedAt }`。type 为 extraction/index_upsert/index_delete/index_rebuild，status 为 pending/running/succeeded/failed/cancelled。记忆页在任务接口成功接入后每 5 秒读取最新任务，隐藏页面或接口出错时停止轮询，手动刷新恢复；不重试生成请求。用户可展开“最近的后台活动”查看抽取失败与错误码，聊天成功状态不会因后台失败而改为失败。

抽取开关查询失败时显示“状态未知”并禁用操作，不把浏览器存储伪装成服务端设置。关闭抽取后，待执行任务是否仍可处理由后端按 v6.1 复核。重建入口只负责提交当前固定用户的重建任务，不接受任意用户 ID。

完整个人数据导出没有在本前端虚构 API。当前按 v6.1 第 13.2 节提供后端数据库导出/备份方法，后续有明确的数据导出契约再增加网页下载入口。
