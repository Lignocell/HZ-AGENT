package com.hzagent.infrastructure.ollama;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hzagent.application.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 调用Ollama，把Java业务层发送的输入包转换成HTTP请求，并解析AI本身返回的回答。
 */

@Component
public class OllamaTextGenerationClient implements TextGenerationClient {

    private static final int MAX_REPLY_UTF8_BYTES = 60_000;

    private static final Logger log = LoggerFactory.getLogger(OllamaTextGenerationClient.class);
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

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
                    .body(toRequestBody(request, false))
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
                    response.evalDuration(),
                    response.loadDuration()
            );
        } catch (RestClientException exception) {
            throw new ModelInvocationException(
                    "调用Ollama接口失败，模型：" + properties.model(), exception);
        }
    }

    @Override
    public ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk, GenerationCancellation cancellation) {

        Objects.requireNonNull(onChunk, "文字处理方法不能为空");
        Objects.requireNonNull(cancellation, "取消控制的对象不能为空");
        cancellation.throwIfCancelled();

        //请求体Java对象
        OllamaChatRequestBody requestBody = toRequestBody(request, true);
        //创建请求
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(UriComponentsBuilder
                        .fromUriString(properties.baseUrl())
                        .pathSegment("api", "chat")  //添加路径
                        .build()
                        .toUri())
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("Accept", MediaType.APPLICATION_NDJSON_VALUE)  //接收对象为NDJSON
                //Java对象--JSON--HTTP请求体
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(requestBody), StandardCharsets.UTF_8))
                .build();
        //向Ollama发送HTTP请求（异步）
        CompletableFuture<HttpResponse<InputStream>> future = httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        //准备保存输入流
        AtomicReference<InputStream> responseBody = new AtomicReference<>();

        ////当用户点击取消后，会调用cancelAction
        Runnable cancelAction = () -> {
            future.cancel(true);
            closeCancelledBody(responseBody.get());
        };
        try {
            cancellation.registerCancelAction(cancelAction);
            HttpResponse<InputStream> response = future.get();  //从之前的请求中获取HTTP响应
            try (InputStream body = response.body()) {  //inputStream使用完需要关闭
                responseBody.set(body);  //将输入流存进去
                //检查是否用户已经取消生成
                cancellation.throwIfCancelled();
                if (response.statusCode() >= 400) {
                    throw new ModelInvocationException("Ollama返回错误状态" + response.statusCode());
                }
                return readStreamingResponse(body, onChunk, cancellation);
            }
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();  //中断线程记录恢复（future.get()会清除记录）
            if (cancellation.isCancelled()) {
                throw new GenerationCancelledException(exception);
            }
            throw new ModelInvocationException("等待Ollama响应时线程被中断", exception);
        } catch (ExecutionException | CancellationException | IOException | JacksonException exception) {
            if (cancellation.isCancelled()) {
                throw new GenerationCancelledException(exception);
            }
            throw new ModelInvocationException("调用Ollama流式接口失败，模型：" + properties.model(), exception);
        } finally {
            cancellation.unregisterCancelAction(cancelAction);
        }

    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record OllamaChatRequestBody(
            String model,
            List<ModelMessage> messages,
            boolean stream,
            boolean think,
            Map<String, Object> format,
            OllamaGenerationOptions options
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record OllamaGenerationOptions(
            @JsonProperty("num_ctx") int contextWindow,  //Ollama要求字段
            @JsonProperty("num_predict") int maxOutputTokens,
            Double temperature
    ) {
    }

    private OllamaChatRequestBody toRequestBody(ModelGenerationInput request, boolean stream) {
        return new OllamaChatRequestBody(
                properties.model(), request.messages(), stream, false, request.outputSchema(),
                new OllamaGenerationOptions(request.contentWindows(), request.maxOutputTokens(), request.temperature()));
    }

    private record OllamaChatResponseBody(
            String model,
            ModelMessage message,
            Boolean done,  //Boolean可以保存null
            @JsonProperty("done_reason") String doneReason,
            @JsonProperty("prompt_eval_count") Long promptEvalCount,  //输入消耗Token数
            @JsonProperty("eval_count") Long evalCount,  //生成消耗Token数
            @JsonProperty("eval_duration") Long evalDuration,
            @JsonProperty("load_duration") Long loadDuration,  //AI模型加载耗时
            String error

    ) {
    }

    private ModelGenerationResult toGenerationResult(OllamaChatResponseBody response, String content) {
        String finishReason = response.doneReason() == null || response.doneReason().isBlank() ? "unknown" : response.doneReason();
        String model = response.model() == null || response.model().isBlank() ? properties.model() : response.model();
        return new ModelGenerationResult(content, finishReason, model,
                response.promptEvalCount(),
                response.evalCount(),
                response.evalDuration(),
                response.loadDuration()
        );
    }

    //开始读取AI生成文字
    private ModelGenerationResult readStreamingResponse(InputStream body, Consumer<String> onChunk,
                                                        GenerationCancellation cancellation) throws IOException {
        StringBuilder builder = new StringBuilder();
        int builderBytes = 0;  //记录字节数

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            cancellation.throwIfCancelled();
            while ((line = reader.readLine()) != null) {
                cancellation.throwIfCancelled();
                if (line.isBlank()) {
                    continue;
                }
                //JSON-->Java对象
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
                    //拼接
                    builder.append(content);
                    //交还给Controller
                    onChunk.accept(content);
                }

                if (Boolean.TRUE.equals(chunk.done())) {
                    cancellation.throwIfCancelled();
                    String content = builder.toString();
                    if (content.isBlank()) {
                        throw new ModelInvocationException("Ollama未生成有效的回复内容");
                    }
                    return toGenerationResult(chunk, content);
                }
            }
        }

        // 取消关闭流时，也可能表现为 EOF，不能误报成协议异常。
        cancellation.throwIfCancelled();
        throw new ModelInvocationException("Ollama流式响应提前结束，未收到done=true");
    }

    //关闭响应流
    private void closeCancelledBody(InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (IOException e) {
            log.warn("关闭Ollama响应流失败", e);
        }
    }
}
