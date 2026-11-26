package com.hzagent;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationCompletionResult;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.conversation.GenerationRegistrationResult.Status;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.ConversationTurn;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = "chat.recover-on-startup=false")
@Transactional
class GenerationRegistrationTest {

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private MessageRepository messageRepository;


    @Test
    void registersUserAndAssistantMessages() {

        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult result =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "你好"
                );

        assertEquals(Status.REGISTERED, result.status());

        // 验证数据库确实生成了非空、不同的主键。
        assertNotNull(result.userMessage().id());
        assertNotNull(result.assistantMessage().id());
        assertNotEquals(
                result.userMessage().id(),
                result.assistantMessage().id()
        );

        assertEquals("user", result.userMessage().role());
        assertEquals("你好", result.userMessage().content());
        assertEquals("completed", result.userMessage().status());
        assertEquals(Long.valueOf(1), result.userMessage().sequence());

        assertEquals("assistant", result.assistantMessage().role());
        assertEquals("", result.assistantMessage().content());
        assertEquals("generating", result.assistantMessage().status());
        assertEquals(Long.valueOf(2), result.assistantMessage().sequence());

        assertEquals(requestId.toString(), result.userMessage().requestId());
        assertEquals(requestId.toString(), result.assistantMessage().requestId());

        assertOnlyOnePairStored(conversation.id(), requestId);
    }

    @Test
    void repeatedRequestDoesNotInsertAgain() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult first =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "你好"
                );

        GenerationRegistrationResult second =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "你好"
                );

        assertEquals(Status.REQUEST_IN_PROGRESS, second.status());
        assertEquals(first.userMessage().id(), second.userMessage().id());
        assertEquals(
                first.assistantMessage().id(),
                second.assistantMessage().id()
        );

        assertOnlyOnePairStored(conversation.id(), requestId);
    }

    @Test
    void sameRequestIdWithDifferentContentReturnsConflict() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        conversationService.registerGeneration(
                conversation.id(), requestId, "你好"
        );

        GenerationRegistrationResult result =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "换一个问题"
                );

        assertEquals(Status.REQUEST_CONTENT_CONFLICT, result.status());
        assertEquals("你好", result.userMessage().content());

        assertOnlyOnePairStored(conversation.id(), requestId);
    }

    @Test
    void busyConversationRejectsAnotherRequest() {
        Conversation conversation = createConversation();
        UUID firstRequestId = UUID.randomUUID();
        UUID secondRequestId = UUID.randomUUID();

        conversationService.registerGeneration(
                conversation.id(), firstRequestId, "你好"
        );

        GenerationRegistrationResult result =
                conversationService.registerGeneration(
                        conversation.id(), secondRequestId, "另一个问题"
                );

        assertEquals(Status.CONVERSATION_BUSY, result.status());
        assertTrue(messageRepository.findByConversationIdAndRequestId(
                conversation.id(), String.valueOf(secondRequestId)
        ).isEmpty());

        assertOnlyOnePairStored(conversation.id(), firstRequestId);
    }

    private Conversation createConversation() {
        return conversationService.createConversation(
                "generation-registration-test"
        );
    }

    private void assertOnlyOnePairStored(
            Long conversationId,
            UUID requestId
    ) {
        assertEquals(
                2,
                messageRepository.findByConversationIdAndRequestId(
                        conversationId, requestId.toString()
                ).size()
        );

        Conversation stored = conversationRepository
                .findById(conversationId)
                .orElseThrow();

        assertEquals(Long.valueOf(3), stored.nextSequence());
    }

    @Test
    void completesAndProtectsStoredReply() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult registration =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "你好"
                );

        ModelGenerationResult generated = new ModelGenerationResult(
                "你好，有什么可以帮你？",
                "stop",
                "test-model",
                10L,
                8L,
                1_000_000L
        );

        assertEquals(
                GenerationCompletionResult.COMPLETED,
                conversationService.completeGeneration(
                        conversation.id(), requestId, generated
                )
        );

        Long assistantId = registration.assistantMessage().id();
        Message saved = messageRepository.findById(assistantId).orElseThrow();

        assertEquals("completed", saved.status());
        assertEquals(generated.content(), saved.content());
        assertEquals(generated.model(), saved.model());
        assertNotNull(saved.completedAt());

        // 相同结果再次保存，应识别为已经完成。
        assertEquals(
                GenerationCompletionResult.ALREADY_COMPLETED,
                conversationService.completeGeneration(
                        conversation.id(), requestId, generated
                )
        );

        Message afterRetry = messageRepository
                .findById(assistantId)
                .orElseThrow();

        assertEquals(saved.completedAt(), afterRetry.completedAt());

        // 同一请求换成另一份结果，不得覆盖原回答。
        ModelGenerationResult different = new ModelGenerationResult(
                "另一份回答",
                "stop",
                "test-model",
                10L,
                5L,
                1_000_000L
        );

        assertEquals(
                GenerationCompletionResult.STATE_CONFLICT,
                conversationService.completeGeneration(
                        conversation.id(), requestId, different
                )
        );
// 回答已经完成，迟到的取消不能改掉原来的回答。
        assertFalse(conversationService.cancelGeneration(
                conversation.id(),
                requestId,
                "迟到的取消内容"
        ));
        Message unchanged = messageRepository
                .findById(assistantId)
                .orElseThrow();

        assertEquals(generated.content(), unchanged.content());
        assertOnlyOnePairStored(conversation.id(), requestId);
    }

    @Test
    void doesNotOverwriteCancelledReply() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult registration =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "你好"
                );

        Long assistantId = registration.assistantMessage().id();

        // 准备场景：这条回复已经被取消，并保存了部分正文。
        // 保存取消时已经收到的文字。
        assertTrue(conversationService.cancelGeneration(
                conversation.id(),
                requestId,
                "已收到的部分回复"
        ));

// 再次保存相同内容，仍然返回成功。
        assertTrue(conversationService.cancelGeneration(
                conversation.id(),
                requestId,
                "已收到的部分回复"
        ));

// 不能用另一份内容覆盖已经保存的取消结果。
        assertFalse(conversationService.cancelGeneration(
                conversation.id(),
                requestId,
                "另一份部分回复"
        ));

        ModelGenerationResult lateResult = new ModelGenerationResult(
                "迟到的完整回复",
                "stop",
                "test-model",
                10L,
                5L,
                1_000_000L
        );

        assertEquals(
                GenerationCompletionResult.STATE_CONFLICT,
                conversationService.completeGeneration(
                        conversation.id(), requestId, lateResult
                )
        );

        Message stored = messageRepository
                .findById(assistantId)
                .orElseThrow();

        assertEquals("cancelled", stored.status());
        assertEquals("已收到的部分回复", stored.content());
        assertOnlyOnePairStored(conversation.id(), requestId);
    }

    @Test
    void savesPartialReplyOnFailureAndAllowsNextRequest() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult registration =
                conversationService.registerGeneration(
                        conversation.id(), requestId, "介绍一下 Java"
                );

        assertTrue(conversationService.failGeneration(
                conversation.id(),
                requestId,
                "Java 是一种",
                "MODEL_STREAM_FAILED"
        ));

        Message stored = messageRepository
                .findById(registration.assistantMessage().id())
                .orElseThrow();

        assertEquals("failed", stored.status());
        assertEquals("Java 是一种", stored.content());
        assertEquals("MODEL_STREAM_FAILED", stored.errorCode());
        assertNotNull(stored.completedAt());

        // 重复保存相同失败结果，应当成功。
        assertTrue(conversationService.failGeneration(
                conversation.id(),
                requestId,
                "Java 是一种",
                "MODEL_STREAM_FAILED"
        ));

        // 迟到的完整回答不能覆盖失败状态。
        ModelGenerationResult lateResult = new ModelGenerationResult(
                "迟到的完整回答",
                "stop",
                "test-model",
                10L,
                5L,
                1_000_000L
        );

        assertEquals(
                GenerationCompletionResult.STATE_CONFLICT,
                conversationService.completeGeneration(
                        conversation.id(), requestId, lateResult
                )
        );

        // 失败状态不再占用会话，下一条请求可以登记。
        assertEquals(
                Status.REGISTERED,
                conversationService.registerGeneration(
                        conversation.id(), UUID.randomUUID(), "下一个问题"
                ).status()
        );
    }

    @Test
    void cancelsBeforeFirstChunkAndAllowsNextRequest() {
        Conversation conversation = createConversation();
        UUID requestId = UUID.randomUUID();

        GenerationRegistrationResult registration =
                conversationService.registerGeneration(
                        conversation.id(),
                        requestId,
                        "你好"
                );

        // 第一段文字还没到达，因此保存的回复是空字符串。
        assertTrue(conversationService.cancelGeneration(
                conversation.id(),
                requestId,
                ""
        ));

        Message stored = messageRepository
                .findById(registration.assistantMessage().id())
                .orElseThrow();

        assertEquals("cancelled", stored.status());
        assertEquals("", stored.content());
        assertNull(stored.errorCode());
        assertNotNull(stored.completedAt());

        // 这次请求已取消，不应该阻止同一会话发送下一条消息。
        assertEquals(
                Status.REGISTERED,
                conversationService.registerGeneration(
                        conversation.id(),
                        UUID.randomUUID(),
                        "下一个问题"
                ).status()
        );
    }

    @Test
    void readsLatestCompletedTurnsInChronologicalOrder() {
        Conversation conversation = createConversation();
        List<ConversationTurn> expected = new ArrayList<>();

        // 保存三轮成功完成的对话。
        for (int i = 1; i <= 3; i++) {
            UUID requestId = UUID.randomUUID();
            String question = "问题" + i;
            String answer = "回答" + i;

            GenerationRegistrationResult registration =
                    conversationService.registerGeneration(
                            conversation.id(), requestId, question
                    );

            ModelGenerationResult result = new ModelGenerationResult(
                    answer, "stop", "test-model",
                    10L, 10L, 1_000_000L
            );

            assertEquals(
                    GenerationCompletionResult.COMPLETED,
                    conversationService.completeGeneration(
                            conversation.id(), requestId, result
                    )
            );

            expected.add(new ConversationTurn(
                    registration.userMessage().sequence(),
                    question,
                    answer
            ));
        }

        // 登记第四轮，模拟当前正在处理的问题。
        GenerationRegistrationResult current =
                conversationService.registerGeneration(
                        conversation.id(),
                        UUID.randomUUID(),
                        "当前问题"
                );

        List<ConversationTurn> actual =
                conversationService.listConversationTurns(
                        conversation.id(),
                        current.userMessage().sequence(),
                        2
                ).orElseThrow();

        // 只取最近两轮，并按从旧到新的顺序返回。
        assertEquals(expected.subList(1, 3), actual);
    }
}