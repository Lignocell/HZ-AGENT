package com.hzagent.application.chat;

import com.hzagent.application.model.TextGenerationClient;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.application.model.ModelGenerationInput;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.application.model.ModelInvocationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 将Controller收到的文字转换为AI接收的文字
 * 接收AI返回的Result，取出content
 */
@Service
public class ChatService {

    private final TextGenerationClient chatModelClient;
    //semaphore相当于令牌,用于并发控制
    private final Semaphore generationSlots = new Semaphore(1);

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);


    public ChatService(TextGenerationClient chatModelClient) {
        this.chatModelClient = chatModelClient;
    }

    //普通调用
    public String chat(String message) {
        ModelGenerationInput request = new ModelGenerationInput(
                List.of(new ModelMessage("user", message)),
                4096,
                512
        );
        ModelGenerationResult result = executeGeneration("normal", () -> chatModelClient.sendMessage(request));
        return result.content();
    }

    //流式调用
    public void streamChat(String message, Consumer<String> onChunk) {
        ModelGenerationInput request = new ModelGenerationInput(
                List.of(new ModelMessage("user", message)),
                4096,
                512
        );
        executeGeneration("stream", () -> chatModelClient.streamMessage(request, onChunk));
    }

    //门禁执行方法
    private <T> T executeGeneration(String mode, Supplier<T> generation) {  //返回结果为T，适应流式返回值
        //每次调用生成一个编号
        String requestId = UUID.randomUUID().toString();
        if (!generationSlots.tryAcquire()) {  //这里采用立即返回，后续可以考虑加入队列等并发限制。
            log.warn("Model generation rejected: requestId={}, mode={}, reason=busy", requestId, mode);
            throw new ModelInvocationException("模型正在生成其他回答，请稍后重试");
        }
        long startedAt = System.nanoTime();
        log.info("Model generation started: requestId={}, mode={}", requestId, mode);

        try {
            T result = generation.get();

            if (result instanceof ModelGenerationResult modelResult) {  //判断result是否是ModelGenerationResult类
                log.info(
                        "Model stats: requestId={}, model={}, finishReason={}, "
                                + "inputTokens={}, outputTokens={}, generationDurationNanos={}",
                        requestId,
                        modelResult.model(),
                        modelResult.finishReason(),
                        modelResult.inputTokens(),
                        modelResult.outputTokens(),
                        modelResult.generationDurationTime()
                );
            }

            log.info(
                    "Model generation completed: requestId={}, mode={}, durationMs={}",
                    requestId,
                    mode,
                    elapsedMillis(startedAt)
            );

            return result;
        } catch (RuntimeException exception) {
            log.warn(
                    "Model generation failed: requestId={}, mode={}, durationMs={}, errorType={}, reason={}",
                    requestId,
                    mode,
                    elapsedMillis(startedAt),
                    exception.getClass().getSimpleName(),
                    exception.getMessage()
            );
            throw exception;
        } finally {
            generationSlots.release();
        }
    }

    private long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

}
