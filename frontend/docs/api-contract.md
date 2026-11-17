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

批量删除由前端逐项复用 `DELETE /conversations/{id}`，不新增后端批量接口，也不承诺整批原子提交。全选仅覆盖当前已加载且符合搜索条件的会话，排除前端已知正在生成的会话；确认后顺序删除。成功项移除本地缓存，失败项保留在弹窗内，用户手动重试时只处理失败项，不自动重放失败请求。完成删除后重新读取会话第一页，并刷新当前打开的记忆页。

`Conversation`：`{ id, title, createdAt, updatedAt }`。

当前 `MessageResponse`：`{ id, conversationId, sequence, role, content, status, model, errorCode, createdAt, completedAt }`。`role` 为 user/assistant/system，助手状态为 generating/completed/cancelled/failed/interrupted。建议后续在响应中增加 `requestId`，让历史消息也能关联生成日志与任务。

删除会话时，Java 在同一事务中先取消来源抽取任务、使来源记忆失效，再删除消息和会话。来自后来新消息的有效记忆不受旧会话删除影响；手动录入的记忆没有来源消息，不随会话删除。完整流程仍待 5A 统一验收。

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

`stats` 可省略，其中字段也可缺失：当前 Controller 提供 inputTokens、outputTokens、finishReason，缺失值可能为 null；Token 和模型速度只取后端真实统计。tokensPerSecond、retrievalDegraded 是后续可选扩展，当前不伪造这些字段。`firstChunkMs` / `elapsedMs` 由前端用 `performance.now()` 自行计算，分别表示从提交到首个非空片段以及从提交到页面收到终态的耗时，不冒充后端持久化或资源清理耗时。`finishReason=length` 可以说明输出达到上限。记忆抽取在回复保存后由后台处理，前端不读取或展示记忆任务状态，`done` 不表示已完成记忆抽取。

`POST /conversations/{id}/generations/{requestId}/cancel`：待实现的幂等请求，可返回 204，或 JSON `{ status }`。停止按钮先发送明确取消请求，然后中断前端读取。取消 HTTP 请求成功只说明请求被接受；没有 SSE 终态时，页面显示“已中断”并提示刷新历史确认状态，只有收到 cancelled 事件才显示“已取消”，不宣称取消清理已经完成。首片段前停止也会发送此请求。页面离开时尽力发送 keepalive 取消请求，再中断读取；卸载页面的请求送达不能得到绝对保证。

单会话请求 ID 幂等、终态条件更新、上游实际取消、数据库事务和 GPU 门禁均由后端保证。浏览器 180 秒等待上限与 12 秒普通 HTTP 超时只是客户端边界，不代替服务端的总截止时间和资源清理。

正式流在等待超时、协议错误或未收到终态就断开时，也会尽力发送明确取消请求；已收到终态或 HTTP 明确拒绝的请求不再取消。取消未确认时仍保留保存状态未知的提示。

## 4. 旧临时 SSE

`POST /chat/stream`，请求 `{ message }`。当前服务端事件格式是 `data:"字符串片段"`、`event:done\ndata:null`、`event:error\ndata:"错误提示"`。只在明确标记“不保存”的临时对话中使用，不把它当成会话内聊天入口。

## 5. 5A 记忆管理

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

`type`：profile/preference/event；当前业务的 `status`：active/superseded/deleted；`origin`：manual/extracted。event 的 key/value 为 null，content 为短文本。数据库统一保存 `content`，响应中的 `memoryValue`、带标签的 `content` 和 `origin` 由服务端派生。手动录入没有来源消息和 evidence，不能伪造对话来源。

点击“来自对话”时，前端按记忆 ID 请求 `GET /memories/{id}/source`，返回已有的 `Conversation` 响应（id/title/createdAt/updatedAt），展示真实标题并支持打开来源会话。不修改记忆列表 DTO，不批量预取来源，不扫描会话历史。手动记忆不请求此接口；来源已删除或不可用时返回 404，页面显示对应提示，不再展示裸消息 ID。

| 方法与地址 | 请求与行为 |
|---|---|
| `POST /memories` | `{ type, memoryKey, memoryValue, content }`，成功返回创建的 Memory |
| `DELETE /memories/{id}` | 204，软删除；服务端阻止后续注入，同源抽取重试不恢复已删除记忆 |
| `GET /memories/{id}/source` | 查询当前用户记忆的来源会话，返回 `Conversation`；记忆或来源不可用时返回 404 |
| `POST /memories/extract-preview` | `{ message }`，返回 `{ candidates: [...] }`，只预览，不保存 |
| `POST /memories/extract-from-message/{messageId}` | 从数据库读取当前用户正常完成的用户消息，抽取并保存，返回 `Memory[]`；无需传原话 |

首批字段为 profile.name、profile.occupation、preference.reply_style、preference.beverage，另可保存少量明确经历/目标。5A 只将固定字段的有效画像和偏好注入聊天，事件的语义召回属于 5B。服务端独立校验允许字段、长度和原话证据。

取消独立编辑和 pending 确认流程，不提供 `PATCH /memories/{id}`。需要修正时可删除后重加，或在聊天中明确说明变化。同值跳过；不同值仅在明确更新且来源更新时替代旧值，旧值进入 superseded；含糊冲突和旧来源跳过，保留旧值。手动新增遇到有效字段或事件重复时返回 409，页面保留表单，不覆盖已有记忆。

按消息抽取返回空数组，可能表示无草稿、同源已处理、重复内容或更新条件不满足，不代表抽取报错，也不承诺一定新增记忆。

记忆页仅展示当前记忆、变更历史、来源、新增和删除。不展示后台任务面板，不轮询任务状态，也不提供 `GET /memories/tasks`。删除来源会话时，相关记忆失效；未来新来源形成的记忆独立处理。

## 6. 自动抽取设置

| 方法与地址 | 响应或请求 |
|---|---|
| `GET /settings/memory` | `{ autoExtraction: boolean }` |
| `PATCH /settings/memory` | 请求与响应均为 `{ autoExtraction: boolean }`；字段不可省略或为 null |

开关保存在 `user.memory_auto_extraction`，默认开启，重启后保留。关闭后不再登记新任务，不再领取已有待处理任务；已有任务暂停，重新开启后继续处理。已经开始的一次抽取允许完成。关闭开关不删除已有记忆，也不影响手动新增、抽取预览和按消息手动抽取。

抽取开关查询失败时显示“状态未知”并禁用操作，不把浏览器存储伪装成服务端设置。

正常回复和抽取任务同事务提交。后台单线程处理，模型忙时稍后再试；真实失败最多重试 3 次，等待 5、10、15 秒。未完成任务（pending + running）上限为 100，达到上限时不登记新任务，仅记录日志，聊天仍正常保存；被跳过的消息不自动补抽。任务状态仅供后端调度、恢复和排错，不进入页面或聊天详情。

## 7. 5B 预留与数据导出

`POST /memories/index/rebuild` 为 5B 预留约定：接受后返回 202 和 `{ taskId }`，不表示已经完成。设置页现有索引重建入口尚无后端实现，不属于 5A 验收项；后续只允许提交当前固定用户的重建任务，不接受任意用户 ID。

完整个人数据导出没有在本前端虚构 API。当前按 v6.1 第 13.2 节提供后端数据库导出/备份方法，后续有明确的数据导出契约再增加网页下载入口。
