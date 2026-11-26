package com.hzagent;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.conversation.GenerationRegistrationResult.Status;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = "chat.recover-on-startup=false")
class GenerationRegistrationConcurrencyTest {

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void sameRequestCanOnlyBeRegisteredOnce() throws Exception {
        Conversation conversation = conversationService.createConversation(
                "same-request-concurrency-test"
        );
        UUID requestId = UUID.randomUUID();

        try {
            List<GenerationRegistrationResult> results = runConcurrently(
                    () -> conversationService.registerGeneration(
                            conversation.id(), requestId, "你好"
                    ),
                    () -> conversationService.registerGeneration(
                            conversation.id(), requestId, "你好"
                    )
            );

            assertStatuses(results, Status.REQUEST_IN_PROGRESS);

            // 两个返回结果应指向同一组消息。
            assertEquals(
                    results.get(0).userMessage().id(),
                    results.get(1).userMessage().id()
            );
            assertEquals(
                    results.get(0).assistantMessage().id(),
                    results.get(1).assistantMessage().id()
            );

            assertOnlyOneGenerationStored(conversation.id());
        } finally {
            cleanup(conversation.id());
        }
    }

    @Test
    void differentRequestsCannotBothStartInSameConversation()
            throws Exception {
        Conversation conversation = conversationService.createConversation(
                "different-request-concurrency-test"
        );
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();

        try {
            List<GenerationRegistrationResult> results = runConcurrently(
                    () -> conversationService.registerGeneration(
                            conversation.id(), firstId, "问题 A"
                    ),
                    () -> conversationService.registerGeneration(
                            conversation.id(), secondId, "问题 B"
                    )
            );

            assertStatuses(results, Status.CONVERSATION_BUSY);
            assertOnlyOneGenerationStored(conversation.id());
        } finally {
            cleanup(conversation.id());
        }
    }

    private List<GenerationRegistrationResult> runConcurrently(
            Callable<GenerationRegistrationResult> first,
            Callable<GenerationRegistrationResult> second
    ) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            Future<GenerationRegistrationResult> firstFuture =
                    pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        return first.call();
                    });

            Future<GenerationRegistrationResult> secondFuture =
                    pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        return second.call();
                    });

            assertTrue(
                    ready.await(5, TimeUnit.SECONDS),
                    "两个工作线程未及时准备完成"
            );

            start.countDown();

            return List.of(
                    firstFuture.get(15, TimeUnit.SECONDS),
                    secondFuture.get(15, TimeUnit.SECONDS)
            );
        } finally {
            start.countDown();
            pool.shutdownNow();

            if (!pool.awaitTermination(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("测试工作线程未及时结束");
            }
        }
    }

    private void assertStatuses(
            List<GenerationRegistrationResult> results,
            Status otherStatus
    ) {
        assertEquals(
                1L,
                results.stream()
                        .filter(result -> result.status() == Status.REGISTERED)
                        .count()
        );
        assertEquals(
                1L,
                results.stream()
                        .filter(result -> result.status() == otherStatus)
                        .count()
        );
    }

    private void assertOnlyOneGenerationStored(Long conversationId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from message where conversation_id = ?",
                Integer.class,
                conversationId
        );

        assertEquals(Integer.valueOf(2), count);

        Conversation stored = conversationRepository
                .findById(conversationId)
                .orElseThrow();

        assertEquals(Long.valueOf(3), stored.nextSequence());
    }

    private void cleanup(Long conversationId) {
        jdbcTemplate.update(
                "delete from message where conversation_id = ?",
                conversationId
        );
        jdbcTemplate.update(
                "delete from conversation where id = ?",
                conversationId
        );
    }
}