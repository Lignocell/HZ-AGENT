package com.hzagent.application.chat;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationCompletionResult;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.memory.MemoryRecallService;
import com.hzagent.application.model.*;

import com.hzagent.domain.conversation.ConversationTurn;
import com.hzagent.domain.conversation.Memory;
import com.hzagent.domain.conversation.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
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
    private final ModelGenerationGate generateGate;

    private final Map<GenerationKey, GenerationTask> generationTasks = new HashMap<>();
    //如果取消先到，生成还没到，先建一条记录；但如果生成一直没到，限制记录
    private static final int MAX_GENERATION_TASKS = 50;
    //只清理尚未开始处理的内容
    private static final long WAITING_TASK_TTL_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ScheduledExecutorService generationTimeoutScheduler;
    private final long generationTimeoutSeconds;
    private final ContextAssembler contextAssembler;
    private final MemoryRecallService memoryRecallService;

    public ChatService(TextGenerationClient chatModelClient,
                       ConversationService conversationService,
                       ContextAssembler contextAssembler,
                       ModelGenerationGate generateGate,
                       ScheduledExecutorService generationTimeoutScheduler,
                       MemoryRecallService memoryRecallService,
                       @Value("${chat.generation-timeout-seconds:120}") long generationTimeoutSeconds
    ) {
        if (generationTimeoutSeconds <= 0) {
            throw new IllegalArgumentException("生成超时秒数必须大于0");
        }

        this.chatModelClient = chatModelClient;
        this.conversationService = conversationService;
        this.generateGate = generateGate;
        this.generationTimeoutScheduler = generationTimeoutScheduler;
        this.generationTimeoutSeconds = generationTimeoutSeconds;
        this.contextAssembler = contextAssembler;
        this.memoryRecallService = memoryRecallService;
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
        if (!generateGate.generateGate()) {  //这里采用立即返回，后续可以考虑加入队列等并发限制。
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
                                + "inputTokens={}, outputTokens={}, generationDurationNanos={},loadDurationNanos={}",
                        requestId,
                        modelResult.model(),
                        modelResult.finishReason(),
                        modelResult.inputTokens(),
                        modelResult.outputTokens(),
                        modelResult.generationDurationTime(),
                        modelResult.loadDurations()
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
            generateGate.releaseGate();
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

        GenerationKey key = new GenerationKey(conversationId, requestId);
        GenerationTask task = generationThreadTask(key, message);
        try {
            //请求令牌
            return executeGeneration("conversation-stream", requestId.toString(),
                    () -> {
                        GenerationRegistrationResult registration = conversationService.registerGeneration(conversationId, requestId, message);
                        if (registration.status() != GenerationRegistrationResult.Status.REGISTERED) {
                            throw new ConversationGenerationException
                                    (registration.status().name(), "请求未被接受" + registration.status(), false, null);  //将枚举名称转化为错误码
                        }
                        long conversationStartedAt = System.nanoTime();
                        //从conversationStartAt到AI开始回复之间的时间
                        long[] firstChunkMs = {-1L};
                        log.info("Conversation generation accepted: requestId={}, conversationId={}, userMessageId={}, assistantMessageId={}",
                                requestId, conversationId, registration.userMessage().id(), registration.assistantMessage().id());
                        //创建空的文字缓冲，防止模型调用中途失败不返回完整结果
                        StringBuilder partialContent = new StringBuilder();

                        ModelGenerationResult result = null;
                        RuntimeException generationFailure = null;

                        ScheduledFuture<?> timeoutTask = null;
                        boolean cancelled;
                        try {
                            //到达时限后停止调用timeout
                            timeoutTask = generationTimeoutScheduler.schedule(task.cancellation::timeout, generationTimeoutSeconds, TimeUnit.SECONDS);
                            //通知调用方已经成功
                            onAccepted.accept(registration);
                            //如果用户刚发送就点击取消，不再调用模型
                            task.cancellation.throwIfCancelled();
                            int contextWindow = 4096;
                            int maxOutputTokens = 2048;
                            //只允许最多读取50轮
                            List<ConversationTurn> history = conversationService
                                    .listConversationTurns(conversationId, registration.userMessage().sequence(), 50)
                                    .orElseThrow(() -> new IllegalStateException("会话不存在，无法读取历史上下文"));
                            List<Memory> memories = memoryRecallService.recallMemory(message);
                            List<ModelMessage> modelMessages = contextAssembler.assemble(history, memories, message, contextWindow, maxOutputTokens);
                            ModelGenerationInput input = new ModelGenerationInput(modelMessages, contextWindow, maxOutputTokens);
                            //查询和组装期间也可能发生取消
                            task.cancellation.throwIfCancelled();
                            result = chatModelClient.streamMessage(input, chunk -> {
                                if (firstChunkMs[0] < 0 && chunk != null && !chunk.isEmpty()) {
                                    firstChunkMs[0] = elapsedMillis(conversationStartedAt);
                                }
                                partialContent.append(chunk);
                                onChunk.accept(chunk);
                            }, task.cancellation);
                        } catch (RuntimeException exception) {
                            //增加一个变量来判断用户是否是主动取消的
                            generationFailure = exception;
                        } finally {
                            cancelled = task.cancellation.stopAcceptingCancellation();
                            //如果安排了计时，取消计时安排。
                            if (timeoutTask != null) {
                                timeoutTask.cancel(false);
                            }
                        }
                        //先判断是否是超时
                        if (task.cancellation.causeByTimeout()) {
                            Boolean saved = saveGenerationFailure(conversationId, requestId, partialContent.toString(), "GENERATION_TIMEOUT");
                            throw new ConversationGenerationException("GENERATION_TIMEOUT", "生成超时，本次模型调用已中断", saved, generationFailure);
                        }
                        //用户主动点击取消
                        if (cancelled || generationFailure instanceof GenerationCancelledException) {
                            Boolean saved = retrySaveCancellation(conversationId, requestId, partialContent.toString());
                            throw new ConversationGenerationException("GENERATION_CANCELLED", "本次生成已取消", saved, generationFailure);
                        }
                        if (generationFailure instanceof ContextInputTooLongException inputFailure) {
                            Boolean saved = saveGenerationFailure(conversationId, requestId, partialContent.toString(), "INPUT_TOO_LONG");
                            throw new ConversationGenerationException("INPUT_TOO_LONG", inputFailure.getMessage(), saved, generationFailure);
                        }
                        if (generationFailure != null) {
                            Boolean saved = saveGenerationFailure(conversationId, requestId, partialContent.toString(), "GENERATION_FAILED");
                            throw new ConversationGenerationException("GENERATION_FAILED", "生成中断，已收到的文字会保留", saved, generationFailure);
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
                        log.info("Conversation generation saved: requestId={}, conversationId={}, assistantMessageId={}, firstChunkMs={}, totalMs={}",
                                requestId, conversationId, registration.assistantMessage().id(), firstChunkMs[0], elapsedMillis(conversationStartedAt));
                        return result;
                    }
            );
        } finally {
            //最后防止占据内存
            removeGenerationTask(key, task);
        }
    }

    //停止请求
    public void requestCancellation(Long conversationId, UUID requestId) {
        Optional<List<Message>> found = conversationService.findRequestMessages(conversationId, requestId);
        //先判断会话是否为空
        if (found.isEmpty()) {
            throw new ConversationGenerationException("NOT_FOUND", "会话不存在", false, null);
        }
        //再判断会话内部是否有消息列表
        List<Message> messages = found.get();
        Optional<Message> assistant = messages.stream().filter(item -> "assistant".equals(item.role())).findFirst();
        if (!messages.isEmpty() && assistant.isEmpty()) {
            throw new IllegalStateException("缺少助手消息");
        }
        if (assistant.isPresent() && !"generating".equals(assistant.get().status())) {
            return;
        }
        //进入取消流程
        GenerationKey key = new GenerationKey(conversationId, requestId);
        GenerationTask task = findTaskForCancellation(key, assistant.isPresent());
        boolean accepted = task.cancellation.cancel();
        //除了判断是否取消被接收，还要判断是否之前取消过
        if (!accepted && !task.cancellation.isCancelled()) {
            throw new ConversationGenerationException("GENERATION_STATE_CONFLICT", "回复已结束并开始保存，不能再取消", null, null);
        }
    }

    private Boolean saveGenerationFailure(Long conversationId, UUID requestId, String partialContent, String errorCode) {
        try {
            return conversationService.failGeneration(conversationId, requestId, partialContent, errorCode);
        } catch (RuntimeException exception) {
            log.error("Failed to save failed reply: requestId={}, errorCode={}", requestId, errorCode, exception);
        }
        return null;
    }

    //数据库保存异常二次重试（缩短主流程）
    private Boolean retrySaveCancellation(Long conversationId, UUID requestId, String partialContent) {
        try {
            try {
                return conversationService.cancelGeneration(conversationId, requestId, partialContent);
            } catch (TransientDataAccessException exception) {
                //暂时性数据库异常，二次重试
                return conversationService.cancelGeneration(conversationId, requestId, partialContent);
            }
        } catch (RuntimeException exception) {
            log.error("Failed to save cancelled reply: requestId={}, errorType={}", requestId, exception.getClass().getSimpleName());
        }
        return null;
    }

    private record GenerationKey(Long conversationId, UUID requestId) {
    }

    private static class GenerationTask {
        private final GenerationCancellation cancellation = new GenerationCancellation();
        //生成线程是否已经接收了这条记录
        private boolean started;
        private String message;
        //判断时间
        private long lastTouchedNanos = System.nanoTime();
    }

    //取出已有记录，没有再创建
    private synchronized GenerationTask getOrCreateGenerationTask(GenerationKey key) {
        long now = System.nanoTime();
        //查找是否有任务
        generationTasks.entrySet().removeIf(entry -> {
            GenerationTask task = entry.getValue();
            return !task.started && now - task.lastTouchedNanos > WAITING_TASK_TTL_NANOS;  //线程还没开始，并且时间已经超过限制
        });
        GenerationTask existing = generationTasks.get(key);
        if (existing != null) {
            return existing;
        }
        if (generationTasks.size() >= MAX_GENERATION_TASKS) {
            throw new ConversationGenerationException("MODEL_BUSY", "待处理的请求过多，请稍后重试", false, null);
        }
        //如果没有记录，那么先创建记录
        GenerationTask created = new GenerationTask();
        generationTasks.put(key, created);
        return created;
    }

    //生成线程接手记录
    private synchronized GenerationTask generationThreadTask(GenerationKey key, String message) {
        GenerationTask task = getOrCreateGenerationTask(key);
        if (task.started) {
            if (!Objects.equals(task.message, message)) {
                throw new ConversationGenerationException("REQUEST_CONTENT_CONFLICT", "相同请求编号不能发送不同内容", false, null);
            }
            throw new ConversationGenerationException("REQUEST_IN_PROGRESS", "这次请求仍在处理中", false, null);
        }
        task.started = true;
        task.message = message;
        return task;
    }

    //取消请求查找记录
    private synchronized GenerationTask findTaskForCancellation(GenerationKey key, boolean messageAlreadyStored) {
        GenerationTask task = generationTasks.get(key);
        if (task == null) {
            //消息已经被数据库保存但是找不到任务
            if (messageAlreadyStored) {
                throw new ConversationGenerationException("GENERATION_STATE_CONFLICT", "没有找到正在运行的请求，请刷新核对", null, null);
            }
            //消息尚未进入数据库，可能是请求先到
            task = getOrCreateGenerationTask(key);
        }
        //更新时间
        if (!task.started) {
            task.lastTouchedNanos = System.nanoTime();
        }
        return task;
    }

    //生成流程退出后删除记录
    private synchronized void removeGenerationTask(GenerationKey key, GenerationTask task) {
        generationTasks.remove(key, task);
    }

}
