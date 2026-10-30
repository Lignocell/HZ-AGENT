package com.hzagent.api.conversation;

import com.hzagent.application.chat.ChatService;
import com.hzagent.application.chat.ConversationGenerationException;
import com.hzagent.application.conversation.ConversationDeletionResult;
import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.Message;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/conversations")
public class ConversationController {

    private static final Logger log = LoggerFactory.getLogger(ConversationController.class);


    private final ConversationService conversationService;
    private final ChatService chatService;
    private final JsonMapper jsonMapper;

    public ConversationController(ConversationService conversationService, ChatService chatService, JsonMapper jsonMapper) {
        this.conversationService = conversationService;
        this.chatService = chatService;
        this.jsonMapper = jsonMapper;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationView create(@Valid @RequestBody CreateConversationInput request) {
        Conversation conversation = conversationService.createConversation(request.title().strip());
        return new ConversationView(
                conversation.id(),
                conversation.title(),
                conversation.createdAt().toInstant(ZoneOffset.UTC),
                conversation.updatedAt().toInstant(ZoneOffset.UTC)
        );
    }

    @GetMapping
    public List<ConversationView> list(
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "page不能小于0")
            int page,

            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "size不能小于1")
            @Max(value = 100, message = "size不能大于100")
            int size
    ) {
        return conversationService.listConversations(page, size).stream()
                .map(conversation -> new ConversationView(
                        conversation.id(),
                        conversation.title(),
                        conversation.createdAt().toInstant(ZoneOffset.UTC),
                        conversation.updatedAt().toInstant(ZoneOffset.UTC)
                )).toList();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable
            @Min(value = 1, message = "会话编号必须大于0")
            Long id
    ) {
        ConversationDeletionResult result = conversationService.deleteConversation(id);
        if (result == ConversationDeletionResult.NOT_FOUND) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        if (result == ConversationDeletionResult.GENERATING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话正在生成回复，请先暂停生成");
        }
    }

    @GetMapping("/{id}/messages")
    public List<ConversationMessageView> Messages(
            @PathVariable("id")
            @Min(value = 1, message = "会话编号必须大于0")
            Long id,

            @RequestParam(name = "beforeSequence", required = false)
            @Min(value = 1, message = "beforeSequence必须大于0")
            Long beforeSequence,

            @RequestParam(name = "limit", defaultValue = "20")
            @Min(value = 1, message = "limit不能小于1")
            @Max(value = 100, message = "limit不能超过100")
            int limit
    ) {
        List<Message> messages = conversationService.listMessages(id, beforeSequence, limit)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在"));

        return messages.stream().map(message -> new ConversationMessageView(
                message.id(),
                message.conversationId(),
                message.sequence(),
                message.role(),
                message.content(),
                message.status(),
                message.model(),
                message.errorCode(),
                message.createdAt().toInstant(ZoneOffset.UTC),
                message.completedAt() == null ? null : message.completedAt().toInstant(ZoneOffset.UTC)
        )).toList();
    }

    @PostMapping("/{id}/generations/{requestId}/cancel")
    public ResponseEntity<?> cancelGeneration(
            @PathVariable("id")
            @Min(value = 1, message = "会话编号必须大于0")
            Long id,
            @PathVariable("requestId")
            UUID requestId) {
        try {
            chatService.requestCancellation(id, requestId);
            return ResponseEntity.noContent().build();  //本次请求被处理，没有正文响应
        } catch (ConversationGenerationException exception) {
            return ResponseEntity.status(httpForCode(exception.code())).body(new StreamError(requestId, exception.code(), exception.getMessage(), exception.saved()));
        }
    }

    @PostMapping(value = "/{id}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)  //SSE格式
    public StreamingResponseBody streamMessages(
            @PathVariable("id")
            @Min(value = 1, message = "会话编号必须大于0")
            Long id,
            @Valid @RequestBody ConversationChatInput input,
            HttpServletResponse response) {
        //设置响应头
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");

        return outputStream -> {
            try {

                ModelGenerationResult result = chatService.generateConversation(id, input.requestId(), input.message(),
                        //onAccepted
                        registration -> sendEventUnchecked(
                                outputStream,
                                StreamEventType.ACCEPTED,
                                new StreamAccepted(input.requestId(), registration.userMessage().id(), registration.assistantMessage().id()),
                                response
                        ),
                        //onChunk
                        chunk -> sendEventUnchecked(outputStream, StreamEventType.DELTA, new StreamDelta(input.requestId(), chunk), response)
                );
                //方法成功返回
                sendEvent(outputStream, StreamEventType.DONE, new StreamDone(
                        input.requestId(),
                        "completed",
                        new StreamStats(result.inputTokens(), result.outputTokens(), result.finishReason())), response);
            } catch (ConversationGenerationException exception) {  //对话业务没有完成
                //网页写入失败异常
                IOException writeFailure = findWriteFailure(exception);
                if (writeFailure != null) {
                    throw writeFailure;
                }
                if ("GENERATION_CANCELLED".equals(exception.code())) {
                    sendEvent(outputStream, StreamEventType.CANCELLED, new StreamCancelled(input.requestId(), "cancelled", exception.saved()), response);
                    return;
                }
                writeError(response, outputStream, httpForCode(exception.code()), new StreamError(
                        input.requestId(), exception.code(), exception.getMessage(), exception.saved()));
            } catch (UncheckedIOException exception) {  //向网页写入数据出现问题
                throw exception.getCause();
            } catch (RuntimeException exception) {  //其他错误
                log.error("Conversation stream failed:requestId={},errorType={}", input.requestId(), exception.getClass().getSimpleName());
                writeError(response, outputStream, HttpStatus.INTERNAL_SERVER_ERROR,
                        new StreamError(input.requestId(), "INTERNAL_ERROR", "请求处理失败", null));
            }
        };
    }

    //将事件组装成SSE流式正文
    private void sendEvent(OutputStream outputStream, StreamEventType eventName, Object data, HttpServletResponse response) throws IOException {
        String event = "event:" + eventName.eventName() + "\ndata:" + jsonMapper.writeValueAsString(data) + "\n\n";
        outputStream.write(event.getBytes(StandardCharsets.UTF_8));
        response.flushBuffer();
    }

    //包装sendEvent（处理异常）
    private void sendEventUnchecked(OutputStream outputStream, StreamEventType evenName, Object data, HttpServletResponse response) {
        try {
            sendEvent(outputStream, evenName, data, response);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeError(HttpServletResponse response, OutputStream outputStream, HttpStatus status, StreamError error) throws IOException {
        //已经开始输出，使用SSE表达失败。
        if (response.isCommitted()) {  //判断还能不能修改HTTP状态
            sendEvent(outputStream, StreamEventType.ERROR, error, response);
            return;
        }
        //正文尚未输出，可以返回正常的HTTP响应。
        response.resetBuffer();
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        outputStream.write(jsonMapper.writeValueAsString(error).getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    //错误码对应哪个HTTP状态（正文还未输出）
    private HttpStatus httpForCode(String code) {
        return switch (code) {
            case "MODEL_BUSY" -> HttpStatus.TOO_MANY_REQUESTS;  //429模型忙
            case "NOT_FOUND" -> HttpStatus.NOT_FOUND;  //404
            case "REQUEST_IN_PROGRESS",
                 "REQUEST_FINISHED",
                 "REQUEST_CONTENT_CONFLICT",
                 "CONVERSATION_BUSY",
                 "GENERATION_STATE_CONFLICT" -> HttpStatus.CONFLICT;  //409冲突
            case "GENERATION_FAILED",
                 "PERSISTENCE_FAILED" -> HttpStatus.SERVICE_UNAVAILABLE;  //503
            case "GENERATION_TIMEOUT" -> HttpStatus.GATEWAY_TIMEOUT;  //504
            case "INPUT_TOO_LONG" -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;  //500内部错误
        };
    }

    //剖析被包装的异常是否存在写出失败异常
    private IOException findWriteFailure(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof UncheckedIOException writeFailure) {
                return writeFailure.getCause();
            }
        }
        return null;
    }

    //DTO
    private record StreamAccepted(UUID requestId, Long userMessageId, Long assistantMessageId) {
    }

    //加入片段（指的是流式输出会不断的输出内容）
    private record StreamDelta(UUID requestId, String content) {
    }

    //完成
    private record StreamDone(UUID requestId, String status, StreamStats stats) {
    }

    //统计
    private record StreamStats(Long inputTokens, Long outputTokens, String finishReason) {
    }

    //错误原因
    private record StreamError(UUID requestId, String code, String message, Boolean saved) {
    }

    //取消结果的保存情况由saved表示
    private record StreamCancelled(UUID requestId, String status, Boolean saved) {
    }

    //chunk事件枚举类
    private enum StreamEventType {
        ACCEPTED("accepted"),  //请求登记成功
        DELTA("delta"),  //新增一段文字
        DONE("done"),  //完整回答已保存成功
        ERROR("error"),  //请求发生错误
        CANCELLED("cancelled");  //请求 取消

        private final String eventName;

        StreamEventType(String eventName) {
            this.eventName = eventName;
        }

        public String eventName() {
            return eventName;
        }
    }
}
