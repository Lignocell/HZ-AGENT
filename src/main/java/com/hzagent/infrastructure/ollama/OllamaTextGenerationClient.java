package com.hzagent.infrastructure.ollama;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.hzagent.application.model.*;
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

/**
 * 调用Ollama，把Java业务层发送的输入包转换成HTTP请求，并解析AI本身返回的回答。
 */

@Component
public class OllamaTextGenerationClient implements TextGenerationClient {
    private final RestClient restClient;
    private final OllamaProperties properties;
    private final JsonMapper jsonMapper;

    public OllamaTextGenerationClient(OllamaProperties properties, JsonMapper jsonMapper) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .build();
    }

    @Override
    public ModelGenerationResult sendMessage(ModelGenerationInput request) {
        try {
            OllamaChatResponseBody response = restClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new OllamaChatRequestBody(
                            properties.model(),
                            request.messages(),
                            false,
                            false,
                            new OllamaGenerationOptions(request.contentWindows(), request.maxOutputTokens())
                    ))
                    .retrieve()
                    .body(OllamaChatResponseBody.class);

            if (response == null) {
                throw new ModelInvocationException("Ollama 返回为空");
            }
            if (response.error() != null && !response.error().isBlank()) {
                throw new ModelInvocationException("Ollama 返回生成错误");
            }
            if (!response.done()) {
                throw new ModelInvocationException("Ollama 未返回生成完成标识");
            }
            ModelMessage assistantMessage = response.message();
            if (assistantMessage == null || !"assistant".equals(assistantMessage.role()) || assistantMessage.content().isBlank()) {
                throw new ModelInvocationException("Ollama 返回中没有有效的助手回复");
            }
            String finishReason = response.doneReason() == null || response.doneReason().isBlank() ? "unknown" : response.doneReason();
            String model = response.model() == null || response.model().isBlank() ? properties.model() : response.model();
            return new ModelGenerationResult(
                    assistantMessage.content(),
                    finishReason,
                    model,
                    response.promptEvalCount(),
                    response.evalCount(),
                    response.evalDuration()
            );
        } catch (RestClientException exception) {
            throw new ModelInvocationException(
                    "调用Ollama接口失败，模型：" + properties.model(), exception);
        }
    }

    @Override
    public void streamMessage(String message, Consumer<String> onChunk) {
        try {
            restClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)  //请求格式
                    .accept(MediaType.APPLICATION_NDJSON)  //相应格式
                    .body(new OllamaChatRequestBody(
                            properties.model(),
                            List.of(new ModelMessage("user", message)),
                            true,  //stream
                            false,
                            new OllamaGenerationOptions(4096, 512)
                    ))
                    .exchange((request, response) -> {
                        if (response.getStatusCode().isError()) {
                            throw new ModelInvocationException("Ollama 返回错误状态：" + response.getStatusCode());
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
                                OllamaChatResponseBody chunk = jsonMapper.readValue(line, OllamaChatResponseBody.class);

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
            throw new ModelInvocationException("调用Ollama流式接口失败，模型：" + properties.model(), exception);
        }
    }

    private record OllamaChatRequestBody(
            String model,
            List<ModelMessage> messages,
            boolean stream,
            boolean think,
            OllamaGenerationOptions options
    ) {
    }

    private record OllamaGenerationOptions(
            @JsonProperty("num_ctx") int contextWindow,  //Ollama要求字段
            @JsonProperty("num_predict") int maxOutputTokens
    ) {
    }

    private record OllamaChatResponseBody(
            String model,
            ModelMessage message,
            boolean done,
            @JsonProperty("done_reason") String doneReason,
            @JsonProperty("prompt_eval_count") Long promptEvalCount,  //输入消耗Token数
            @JsonProperty("eval_count") Long evalCount,  //生成消耗Token数
            @JsonProperty("eval_duration") Long evalDuration,
            String error

    ) {
    }
}
