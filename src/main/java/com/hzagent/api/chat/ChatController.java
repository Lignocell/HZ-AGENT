package com.hzagent.api.chat;

import com.hzagent.application.model.ModelInvocationException;
import com.hzagent.application.chat.ChatService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * 接收用户发送HTTP请求，将JSON按相应格式进行转换。
 * 接收Service发送回的Content，返回给前端用户。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;
    private final JsonMapper jsonMapper;

    public ChatController(ChatService chatService, JsonMapper jsonMapper) {
        this.chatService = chatService;
        this.jsonMapper = jsonMapper;
    }

    @PostMapping
    public ChatReply chat(@Valid @RequestBody ChatInput chatRequest) {
        String reply = chatService.chat(chatRequest.message());
        return new ChatReply(reply);
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public StreamingResponseBody stream(@Valid @RequestBody ChatInput chatRequest) {
        //outputStream表示通往浏览器的通道
        return outputStream -> {
            try {
                chatService.streamChat(chatRequest.message(), chunk -> {
                    try {
                        //序列化
                        String event = "data:" + jsonMapper.writeValueAsString(chunk) + "\n\n";
                        outputStream.write(event.getBytes(StandardCharsets.UTF_8));
                        outputStream.flush();
                    } catch (IOException exception) {
                        throw new UncheckedIOException(exception);
                    }
                });
                outputStream.write("event:done\ndata:null\n\n".getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            }catch (ModelInvocationException exception) {
                String errorEvent = "event:error\ndata:"+jsonMapper.writeValueAsString(exception.getMessage())+"\n\n";
                outputStream.write(errorEvent.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            }catch (UncheckedIOException exception) {
                throw exception.getCause();
            }
        };
    }

}
