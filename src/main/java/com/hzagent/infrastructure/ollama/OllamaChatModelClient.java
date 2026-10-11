package com.hzagent.infrastructure.ollama;

import com.hzagent.application.ChatModelClient;
import com.hzagent.application.ChatModelException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

@Component
public class OllamaChatModelClient implements ChatModelClient {
    private final RestClient restClient;
    private final OllamaProperties properties;
    private final JsonMapper jsonMapper;

    public OllamaChatModelClient(OllamaProperties properties, JsonMapper jsonMapper) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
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
        } catch (RestClientException exception) {
            throw new ChatModelException(
                    "无法连接Ollama，请确认Ollama正常打开，且模型：" + properties.model() + "正常可用", exception);
        }
    }

    @Override
    public void streamMessage(String message, Consumer<String> onChunk) {
        try {
            restClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)  //请求格式
                    .accept(MediaType.APPLICATION_NDJSON)  //相应格式
                    .body(new OllamaChatRequest(
                            properties.model(),
                            List.of(new OllamaMessage("user", message)),
                            true,  //stream
                            false
                    ))
                    .exchange((request, response) -> {
                        if (response.getStatusCode().isError()) {
                            throw new ChatModelException("Ollama 返回错误状态：" + response.getStatusCode());
                        }
                        try (BufferedReader reader = new BufferedReader(
                                //原始字节流转UTF-8
                                new InputStreamReader(response.getBody(), StandardCharsets.UTF_8)
                        )) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.isBlank()) {
                                    continue;
                                }
                                //需要解析的JSON，把JSON转换为Java对象。
                                //jsonMapper是Jackson提供的转换工具（反序列化）
                                OllamaChatResponse chunk = jsonMapper.readValue(line, OllamaChatResponse.class);

                                if (chunk.message() != null && chunk.message().content() != null && !chunk.message().content().isEmpty()) {
                                    onChunk.accept(chunk.message().content());
                                }
                                if (chunk.done()) {
                                    break;
                                }
                            }
                        }
                        return null;
                    });
        } catch (RestClientException | JacksonException exception) {
            throw new ChatModelException("调用Ollama流式接口失败，模型：" + properties.model(), exception);
        }
    }

    private record OllamaChatRequest(
            String model,
            List<OllamaMessage> messages,
            boolean stream,
            boolean think
    ) {
    }

    private record OllamaChatResponse(OllamaMessage message, boolean done) {
    }

    private record OllamaMessage(String role, String content) {
    }
}
