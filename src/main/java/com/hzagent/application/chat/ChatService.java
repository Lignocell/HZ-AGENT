package com.hzagent.application.chat;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationCompletionResult;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.model.TextGenerationClient;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.application.model.ModelGenerationInput;
import com.hzagent.application.model.ModelGenerationResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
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
    private final ConversationService conversationService;
    //semaphore相当于令牌,用于并发控制
    private final Semaphore generationSlots = new Semaphore(1);

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);


    public ChatService(TextGenerationClient chatModelClient, ConversationService conversationService) {
        this.chatModelClient = chatModelClient;
        this.conversationService = conversationService;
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
    private <T> T executeGeneration(String mode, String requestId, Supplier<T> generation) {  //返回结果为T，适应流式返回
        if (!generationSlots.tryAcquire()) {  //这里采用立即返回，后续可以考虑加入队列等并发限制。
            log.warn("Model generation rejected: requestId={}, mode={}, reason=busy", requestId, mode);
            throw new ConversationGenerationException("MODEL_BUSY", "模型正在生成其他回答，请稍后重试", false, null);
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

    //重载原来的两参数版本转接到三参数
    private <T> T executeGeneration(String mode, Supplier<T> generation) {
        return executeGeneration(mode, UUID.randomUUID().toString(), generation);
    }

    private long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    //登记->生成->保存
    public ModelGenerationResult generateConversation(Long conversationId, UUID requestId, String message,
                                                      Consumer<GenerationRegistrationResult> onAccepted,
                                                      Consumer<String> onChunk) {
        //onAccepted表示消息登记成功后把结果传给Controller(是否成功录入数据库)
        //onChunk表示AI生成的内容交给Controller，再返回给网页
        //这里的回调是为了网页在等待期间及时回复消息，用来进行流式传输，如果等到方法全部实再返回不能算是流式了
        Objects.requireNonNull(conversationId, "会话编号不能为空");
        Objects.requireNonNull(requestId, "请求编号不能为空");
        Objects.requireNonNull(onAccepted, "入库登记情况结果不能为空");
        Objects.requireNonNull(onChunk, "文字处理方法不能为空");
        //请求令牌
        return executeGeneration("conversation-stream", requestId.toString(),
                () -> {
                    GenerationRegistrationResult registration = conversationService.registerGeneration(conversationId, requestId, message);
                    if (registration.status() != GenerationRegistrationResult.Status.REGISTERED) {
                        throw new ConversationGenerationException
                                (registration.status().name(), "请求未被接受" + registration.status(), false, null);  //将枚举名称转化为错误码
                    }
                    //创建空的文字缓冲，防止模型调用中途失败不返回完整结果
                    StringBuilder partialContent = new StringBuilder();
                    ModelGenerationResult result;
                    try {
                        //通知调用方已经成功
                        onAccepted.accept(registration);
                        ModelGenerationInput input = new ModelGenerationInput(List.of(new ModelMessage("user", message)), 4096, 2048);
                        result = chatModelClient.streamMessage(input, chunk -> {
                            partialContent.append(chunk);
                            onChunk.accept(chunk);
                        });
                    } catch (RuntimeException exception) {
                        Boolean saved = saveGenerationFailure(conversationId, requestId, partialContent.toString());
                        throw new ConversationGenerationException("GENERATION_FAILED", "生成中断，已收到的文字会保留", saved, exception);
                    }
                    //生成结束，开始生成后的保存
                    GenerationCompletionResult completion;
                    try {
                        try {
                            completion = conversationService.completeGeneration(conversationId, requestId, result);
                        } catch (TransientDataAccessException exception) {  //可能恢复的暂时性数据库异常
                            completion = conversationService.completeGeneration(conversationId, requestId, result);
                        }
                    } catch (RuntimeException exception) {
                        throw new ConversationGenerationException
                                ("PERSISTENCE_FAILED", "回复已经生成，但最终保存结果未能确认，请刷新历史核对", null, exception);
                    }
                    if (completion != GenerationCompletionResult.COMPLETED && completion != GenerationCompletionResult.ALREADY_COMPLETED) {
                        throw new ConversationGenerationException
                                ("GENERATION_STATE_CONFLICT", "无法保存本次结果，请刷新历史确认最终状态", false, null);
                    }
                    return result;
                }

        );
    }

    private Boolean saveGenerationFailure(Long conversationId, UUID requestId, String partialContent) {
        try {
            return conversationService.failGeneration(conversationId, requestId, partialContent, "GENERATION_FAILED");
        } catch (RuntimeException exception) {
            log.error("Failed to persist generation failure: "
                    + "requestId={}, errorType={}", requestId, exception.getClass().getSimpleName()
            );
        }
        return null;
    }
}
