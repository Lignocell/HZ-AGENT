package com.hzagent;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.conversation.GenerationRegistrationResult.Status;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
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
}