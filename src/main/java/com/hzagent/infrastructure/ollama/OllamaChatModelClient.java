package com.hzagent.infrastructure.ollama;

import com.hzagent.application.ChatModelClient;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

@Component
public class OllamaChatModelClient implements ChatModelClient {
    private final RestClient restClient;
    private final OllamaProperties properties;

    public OllamaChatModelClient(OllamaProperties properties) {
        this.properties = properties;
        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .build();
    }

    @Override
    public String sendMessage(String message) {
        OllamaChatResponse response = restClient.post()
                .uri("/api/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new OllamaChatRequest(
                        properties.model(),
                        List.of(new OllamaMessage("user", message)),
                        false,
                        false
                ))
                .retrieve()
                .body(OllamaChatResponse.class);

        if (response == null) {
            throw new IllegalStateException("Ollama 返回为空");
        }
        OllamaMessage assistantMessage=response.message();
        if (assistantMessage == null || assistantMessage.content() == null) {
            throw new IllegalStateException("Ollama 返回中没有 message.content");
        }

        return assistantMessage.content();
    }

    private record OllamaChatRequest(
            String model,
            List<OllamaMessage> messages,
            boolean stream,
            boolean think
    ) {
    }

    private record OllamaChatResponse(OllamaMessage message) {
    }

    private record OllamaMessage(String role, String content) {
    }
}
