package com.hzagent.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Service
public class ChatService {
    private final ChatModelClient chatModelClient;
    //semaphore相当于令牌,用于并发控制
    private final Semaphore generationSlots = new Semaphore(1);
    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    public ChatService(ChatModelClient chatModelClient) {
        this.chatModelClient = chatModelClient;
    }

    public String chat(String message) {
        return executeGeneration(
                "normal",
                () -> chatModelClient.sendMessage(message)
        );
    }

    public void streamChat(String message, Consumer<String> onChunk) {
        executeGeneration("stream", () -> {
            chatModelClient.streamMessage(message, onChunk);
            return null;
        });
    }

    private <T> T executeGeneration(String mode, Supplier<T> generation) {  //返回结果为T，适应流式返回值
        //每次调用生成一个编号
        String requestId = UUID.randomUUID().toString();
        if (!generationSlots.tryAcquire()) {  //这里采用立即返回，后续可以考虑加入队列等并发限制。
            log.warn("Model generation rejected: requestId={}, mode={}, reason=busy", requestId, mode);
            throw new ChatModelException("模型正在生成其他回答，请稍后重试");
        }
        long startedAt = System.nanoTime();
        log.info("Model generation started: requestId={}, mode={}", requestId, mode);

        try {
            T result = generation.get();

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