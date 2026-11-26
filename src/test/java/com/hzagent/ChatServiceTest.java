package com.hzagent;

import com.hzagent.application.chat.ChatService;
import com.hzagent.application.chat.ContextAssembler;
import com.hzagent.application.chat.ConversationGenerationException;
import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationCompletionResult;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.memory.vector.MemoryRecallService;
import com.hzagent.application.model.GenerationCancellation;
import com.hzagent.application.model.GenerationCancelledException;
import com.hzagent.application.model.ModelGenerationGate;
import com.hzagent.application.model.ModelGenerationInput;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.application.model.ModelInvocationException;
import com.hzagent.application.model.TextGenerationClient;
import com.hzagent.domain.conversation.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Timeout(15)
class ChatServiceTest {

    private ConversationService conversationService;
    private MemoryRecallService memoryRecallService;
    private ModelGenerationGate gate;
    private ScheduledExecutorService timeoutScheduler;
    private ContextAssembler contextAssembler;

    @BeforeEach
    void setUp() {
        conversationService = mock(ConversationService.class);
        memoryRecallService = mock(MemoryRecallService.class);
        gate = new ModelGenerationGate();
        timeoutScheduler = Executors.newSingleThreadScheduledExecutor();
        contextAssembler = new ContextAssembler();

        when(memoryRecallService.recallMemory(any())).thenReturn(List.of());
    }

    @AfterEach
    void tearDown() {
        timeoutScheduler.shutdownNow();
    }

    @Test
    void failsGenerationSavesPartialContentAndReleasesGate() {
        Long conversationId = 10L;
        UUID requestId = UUID.randomUUID();
        stubSuccessfulRegistration(conversationId, requestId, "你好");
        when(conversationService.failGeneration(conversationId, requestId, "部分回复", "GENERATION_FAILED"))
                .thenReturn(true);

        TextGenerationClient failingClient = new StubTextGenerationClient() {
            @Override
            public ModelGenerationResult streamMessage(ModelGenerationInput request,
                                                       Consumer<String> onChunk,
                                                       GenerationCancellation cancellation) {
                onChunk.accept("部分回复");
                throw new ModelInvocationException("模拟模型连接失败");
            }
        };

        ChatService chatService = new ChatService(
                failingClient, conversationService, contextAssembler, gate, timeoutScheduler, memoryRecallService, 10
        );

        ConversationGenerationException ex = assertThrows(
                ConversationGenerationException.class,
                () -> chatService.generateConversation(conversationId, requestId, "你好", reg -> {}, chunk -> {})
        );

        assertEquals("GENERATION_FAILED", ex.code());
        assertEquals(Boolean.TRUE, ex.saved());
        verify(conversationService).failGeneration(conversationId, requestId, "部分回复", "GENERATION_FAILED");
        assertGateReleased();
    }

    @Test
    void timesOutSlowGenerationAndReleasesGate() {
        Long conversationId = 11L;
        UUID requestId = UUID.randomUUID();
        stubSuccessfulRegistration(conversationId, requestId, "请写一篇长文章");
        when(conversationService.failGeneration(conversationId, requestId, "先输出一点", "GENERATION_TIMEOUT"))
                .thenReturn(true);

        TextGenerationClient slowClient = new StubTextGenerationClient() {
            @Override
            public ModelGenerationResult streamMessage(ModelGenerationInput request,
                                                       Consumer<String> onChunk,
                                                       GenerationCancellation cancellation) {
                onChunk.accept("先输出一点");
                CountDownLatch cancelled = new CountDownLatch(1);
                cancellation.registerCancelAction(cancelled::countDown);
                try {
                    if (!cancelled.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("超时信号未按预期触发");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new GenerationCancelledException();
            }
        };

        ChatService chatService = new ChatService(
                slowClient, conversationService, contextAssembler, gate, timeoutScheduler, memoryRecallService, 1
        );

        ConversationGenerationException ex = assertThrows(
                ConversationGenerationException.class,
                () -> chatService.generateConversation(conversationId, requestId, "请写一篇长文章", reg -> {}, chunk -> {})
        );

        assertEquals("GENERATION_TIMEOUT", ex.code());
        assertEquals(Boolean.TRUE, ex.saved());
        verify(conversationService).failGeneration(conversationId, requestId, "先输出一点", "GENERATION_TIMEOUT");
        assertGateReleased();
    }

    @Test
    void rejectsConcurrentRequestWithModelBusy() throws Exception {
        Long conversationId = 12L;
        UUID firstRequestId = UUID.randomUUID();
        UUID secondRequestId = UUID.randomUUID();
        stubSuccessfulRegistration(conversationId, firstRequestId, "第一个问题");
        when(conversationService.completeGeneration(eq(conversationId), eq(firstRequestId), any()))
                .thenReturn(GenerationCompletionResult.COMPLETED);

        CountDownLatch inModel = new CountDownLatch(1);
        CountDownLatch releaseModel = new CountDownLatch(1);

        TextGenerationClient blockingClient = new StubTextGenerationClient() {
            @Override
            public ModelGenerationResult streamMessage(ModelGenerationInput request,
                                                       Consumer<String> onChunk,
                                                       GenerationCancellation cancellation) {
                inModel.countDown();
                try {
                    assertTrue(releaseModel.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                onChunk.accept("回答完成");
                return new ModelGenerationResult("回答完成", "stop", "test-model", 10L, 4L, 1_000_000L);
            }
        };

        ChatService chatService = new ChatService(
                blockingClient, conversationService, contextAssembler, gate, timeoutScheduler, memoryRecallService, 10
        );

        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<ModelGenerationResult> firstCall = worker.submit(() ->
                    chatService.generateConversation(conversationId, firstRequestId, "第一个问题", reg -> {}, chunk -> {})
            );
            assertTrue(inModel.await(5, TimeUnit.SECONDS));

            ConversationGenerationException busyEx = assertThrows(
                    ConversationGenerationException.class,
                    () -> chatService.generateConversation(conversationId, secondRequestId, "第二个问题", reg -> {}, chunk -> {})
            );
            assertEquals("MODEL_BUSY", busyEx.code());
            assertEquals(Boolean.FALSE, busyEx.saved());

            releaseModel.countDown();
            ModelGenerationResult result = firstCall.get(5, TimeUnit.SECONDS);
            assertEquals("回答完成", result.content());
            assertGateReleased();
        } finally {
            releaseModel.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void cancelsActiveGenerationSavesPartialContentAndReleasesGate() throws Exception {
        Long conversationId = 13L;
        UUID requestId = UUID.randomUUID();
        Message assistantGenerating = new Message(
                202L, conversationId, requestId.toString(), 2L,
                "assistant", "", "generating", null, null, LocalDateTime.now(), null
        );
        stubSuccessfulRegistration(conversationId, requestId, "讲个故事");
        when(conversationService.findRequestMessages(conversationId, requestId))
                .thenReturn(Optional.of(List.of(assistantGenerating)));
        when(conversationService.cancelGeneration(conversationId, requestId, "从前有座山"))
                .thenReturn(true);

        CountDownLatch startedStreaming = new CountDownLatch(1);
        CountDownLatch cancelledSignal = new CountDownLatch(1);

        TextGenerationClient cancellableClient = new StubTextGenerationClient() {
            @Override
            public ModelGenerationResult streamMessage(ModelGenerationInput request,
                                                       Consumer<String> onChunk,
                                                       GenerationCancellation cancellation) {
                cancellation.registerCancelAction(cancelledSignal::countDown);
                onChunk.accept("从前有座山");
                startedStreaming.countDown();
                try {
                    assertTrue(cancelledSignal.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new GenerationCancelledException();
            }
        };

        ChatService chatService = new ChatService(
                cancellableClient, conversationService, contextAssembler, gate, timeoutScheduler, memoryRecallService, 10
        );

        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<ConversationGenerationException> future = worker.submit(() -> assertThrows(
                    ConversationGenerationException.class,
                    () -> chatService.generateConversation(conversationId, requestId, "讲个故事", reg -> {}, chunk -> {})
            ));

            assertTrue(startedStreaming.await(5, TimeUnit.SECONDS));
            chatService.requestCancellation(conversationId, requestId);

            ConversationGenerationException ex = future.get(5, TimeUnit.SECONDS);
            assertEquals("GENERATION_CANCELLED", ex.code());
            assertEquals(Boolean.TRUE, ex.saved());
            verify(conversationService).cancelGeneration(conversationId, requestId, "从前有座山");
            assertGateReleased();
        } finally {
            cancelledSignal.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void reportsPersistenceFailureAndReleasesGateWhenCompleteGenerationFails() {
        Long conversationId = 14L;
        UUID requestId = UUID.randomUUID();
        stubSuccessfulRegistration(conversationId, requestId, "保存测试");
        when(conversationService.completeGeneration(eq(conversationId), eq(requestId), any()))
                .thenThrow(new IllegalStateException("模拟数据库写入失败"));

        TextGenerationClient okClient = new StubTextGenerationClient() {
            @Override
            public ModelGenerationResult streamMessage(ModelGenerationInput request,
                                                       Consumer<String> onChunk,
                                                       GenerationCancellation cancellation) {
                onChunk.accept("完整回复");
                return new ModelGenerationResult("完整回复", "stop", "test-model", 10L, 4L, 1_000_000L);
            }
        };

        ChatService chatService = new ChatService(
                okClient, conversationService, contextAssembler, gate, timeoutScheduler, memoryRecallService, 10
        );

        ConversationGenerationException ex = assertThrows(
                ConversationGenerationException.class,
                () -> chatService.generateConversation(conversationId, requestId, "保存测试", reg -> {}, chunk -> {})
        );

        assertEquals("PERSISTENCE_FAILED", ex.code());
        assertNull(ex.saved());
        assertGateReleased();
    }

    private void stubSuccessfulRegistration(Long conversationId, UUID requestId, String userText) {
        Message userMsg = new Message(
                101L, conversationId, requestId.toString(), 1L,
                "user", userText, "completed", null, null, LocalDateTime.now(), LocalDateTime.now()
        );
        Message assistantMsg = new Message(
                102L, conversationId, requestId.toString(), 2L,
                "assistant", "", "generating", null, null, LocalDateTime.now(), null
        );
        when(conversationService.registerGeneration(conversationId, requestId, userText))
                .thenReturn(new GenerationRegistrationResult(
                        GenerationRegistrationResult.Status.REGISTERED, userMsg, assistantMsg
                ));
        when(conversationService.listConversationTurns(eq(conversationId), anyLong(), anyInt()))
                .thenReturn(Optional.of(List.of()));
    }

    private void assertGateReleased() {
        assertTrue(gate.tryAcquire(), "异常或结束后并发门禁名额必须释放");
        gate.release();
    }

    private abstract static class StubTextGenerationClient implements TextGenerationClient {
        @Override
        public ModelGenerationResult sendMessage(ModelGenerationInput request) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk) {
            return streamMessage(request, onChunk, new GenerationCancellation());
        }
    }
}
