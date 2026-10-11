package com.hzagent.api;

import com.hzagent.application.ChatModelException;
import com.hzagent.application.ChatService;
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
    public ChatResponse chat(@Valid @RequestBody ChatRequest chatRequest) {
        String reply = chatService.chat(chatRequest.message());
        return new ChatResponse(reply);
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public StreamingResponseBody stream(@Valid @RequestBody ChatRequest chatRequest) {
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
            }catch (ChatModelException exception) {
                String errorEvent = "event:error\ndata:"+jsonMapper.writeValueAsString(exception.getMessage())+"\n\n";
                outputStream.write(errorEvent.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            }catch (UncheckedIOException exception) {
                throw exception.getCause();
            }
        };
    }

}
