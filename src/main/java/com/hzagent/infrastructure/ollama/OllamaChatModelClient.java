package com.hzagent.infrastructure.ollama;

import com.hzagent.application.ChatModelClient;
import com.hzagent.application.ChatModelException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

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
        try {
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
            OllamaMessage assistantMessage = response.message();
            if (assistantMessage == null || assistantMessage.content() == null) {
                throw new IllegalStateException("Ollama 返回中没有 message.content");
            }

            return assistantMessage.content();
        }catch (RestClientException exception) {
            throw new ChatModelException(
                    "无法连接Ollama，请确认Ollama正常打开，且模型：" +properties.model()+"正常可用",exception);
        }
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
