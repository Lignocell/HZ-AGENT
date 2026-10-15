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

    private static final int MAX_REPLY_UTF8_BYTES = 60_000;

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
            if (!Boolean.TRUE.equals(response.done())) {  //当done为null时，通过这样也可以返回false，防止空指针异常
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
    public ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk) {
        try {
            return restClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)  //请求格式
                    .accept(MediaType.APPLICATION_NDJSON)  //相应格式
                    .body(new OllamaChatRequestBody(
                            properties.model(),
                            request.messages(),
                            true,  //stream
                            false,
                            new OllamaGenerationOptions(request.contentWindows(), request.maxOutputTokens())
                    ))
                    .exchange((httpRequest, httpResponse) -> {
                        if (httpResponse.getStatusCode().isError()) {
                            throw new ModelInvocationException("Ollama 返回错误状态：" + httpResponse.getStatusCode());
                        }
                        StringBuilder builder = new StringBuilder();
                        int builderBytes = 0;
                        try (BufferedReader reader = new BufferedReader(
                                //原始字节流转UTF-8
                                new InputStreamReader(httpResponse.getBody(), StandardCharsets.UTF_8)
                        )) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.isBlank()) {
                                    continue;
                                }
                                //需要解析的JSON，把JSON转换为Java对象。
                                //jsonMapper是Jackson提供的转换工具（反序列化）
                                OllamaChatResponseBody chunk = jsonMapper.readValue(line, OllamaChatResponseBody.class);

                                if (chunk == null) {
                                    throw new ModelInvocationException("Ollama返回了空的流式事件");
                                }
                                if (chunk.error() != null && !chunk.error().isBlank()) {
                                    throw new ModelInvocationException("Ollama 返回生成错误");
                                }
                                ModelMessage assistantMessage = chunk.message();
                                if (assistantMessage == null && !Boolean.TRUE.equals(chunk.done())) {
                                    throw new ModelInvocationException("Ollama流式事件缺少消息");
                                }
                                if (assistantMessage != null) {
                                    if (!"assistant".equals(assistantMessage.role())) {
                                        throw new ModelInvocationException("Ollama返回了不支持的回复角色");
                                    }

                                    String content = assistantMessage.content();
                                    if (!content.isEmpty()) {
                                        builderBytes += content.getBytes(StandardCharsets.UTF_8).length;
                                        if (builderBytes > MAX_REPLY_UTF8_BYTES) {
                                            throw new ModelInvocationException("回复超过了最大长度，已停止读取");
                                        }
                                    }
                                    builder.append(content);
                                    onChunk.accept(content);
                                }


                                if (Boolean.TRUE.equals(chunk.done())) {
                                    String content = builder.toString();
                                    if (content.isBlank()) {
                                        throw new ModelInvocationException("Ollama未生成有效的回复内容");
                                    }
                                    return toGenerationResult(chunk, content);
                                }
                            }
                        }
                        throw new ModelInvocationException("Ollama流式相应提前结束，未收到done=true");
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
            Boolean done,  //Boolean可以保存null
            @JsonProperty("done_reason") String doneReason,
            @JsonProperty("prompt_eval_count") Long promptEvalCount,  //输入消耗Token数
            @JsonProperty("eval_count") Long evalCount,  //生成消耗Token数
            @JsonProperty("eval_duration") Long evalDuration,
            String error

    ) {
    }

    private ModelGenerationResult toGenerationResult(OllamaChatResponseBody response, String content) {
        String finishReason = response.doneReason() == null || response.doneReason().isBlank() ? "unknown" : response.doneReason();
        String model = response.model() == null || response.model().isBlank() ? properties.model() : response.model();
        return new ModelGenerationResult(
                content,
                finishReason,
                model,
                response.promptEvalCount(),
                response.evalCount(),
                response.evalDuration()
        );
    }
}
