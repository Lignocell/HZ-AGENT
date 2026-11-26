package com.hzagent;

import com.hzagent.application.memory.MemoryConflictException;
import com.hzagent.application.memory.MemoryDraft;
import com.hzagent.application.memory.MemoryService;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.memory.Memory;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockMakers;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MemoryServiceTest {

    private static final long USER_ID = 1L;
    private static final long SOURCE_ID = 230L;
    private static final long CONVERSATION_ID = 9L;
    private static final LocalDateTime CREATED_AT =
            LocalDateTime.of(2026, 11, 11, 9, 0);

    // 三个仓储都是接口，使用普通代理即可，不启动 Spring 或连接数据库。
    private final MemoryRepository memories = mock(
            MemoryRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MessageRepository messages = mock(
            MessageRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final ConversationRepository conversations = mock(
            ConversationRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryIndexTaskRepository indexTasks = mock(
            MemoryIndexTaskRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryService service = new MemoryService(
            memories, messages, conversations, indexTasks
    );

    @Test
    void skipsTheSameFactAndLooksItUpByKeyInsteadOfContent() {
        String source = "我是学生";
        prepareSource(source);
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID)).thenReturn(List.of());
        when(memories.findActiveByKeyForUpdate(USER_ID, "profile.occupation"))
                .thenReturn(Optional.of(memory(
                        22L, "profile", "profile.occupation", "学生", 17L, "active"
                )));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft("profile", "profile.occupation", "学生", source, false)
        ));

        assertTrue(result.isEmpty());
        verify(memories).findActiveByKeyForUpdate(USER_ID, "profile.occupation");
        verify(memories, never()).save(any(Memory.class));
    }

    @Test
    void skipsAnEventWithExactlyTheSameContent() {
        String content = "计划完成 HZ-AGENT 核心版本";
        String source = "我的目标是" + content;
        prepareSource(source);
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID)).thenReturn(List.of());
        when(memories.findActiveEventByContentForUpdate(USER_ID, content))
                .thenReturn(Optional.of(memory(
                        27L, "event", null, content, 17L, "active"
                )));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft("event", null, content, source, false)
        ));

        assertTrue(result.isEmpty());
        verify(memories, never()).save(any(Memory.class));
    }

    @Test
    void skipsADifferentValueWithoutExplicitUpdateIntent() {
        String source = "我的职业是Java后端实习生";
        prepareSource(source);
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID)).thenReturn(List.of());
        when(memories.findActiveByKeyForUpdate(USER_ID, "profile.occupation"))
                .thenReturn(Optional.of(memory(
                        22L, "profile", "profile.occupation", "学生", 17L, "active"
                )));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "profile", "profile.occupation", "Java后端实习生",
                        source, false
                )
        ));

        assertTrue(result.isEmpty());
        assertNoMemoryChanges();
    }

    @Test
    void replacesOlderChatMemoryBeforeInsertingTheNewValue() {
        String source = "我现在不喜欢咖啡了，以后改喝茶";
        prepareSource(source);
        // 旧消息可以处理得较晚，不能拿记忆的入库时间代替消息先后。
        Memory current = memory(
                22L, "preference", "preference.beverage", "喜欢咖啡", 17L,
                "active", CREATED_AT.plusMinutes(5)
        );
        Memory saved = memory(
                28L, "preference", "preference.beverage", "不喜欢咖啡，喜欢茶",
                SOURCE_ID, "active"
        );
        prepareExistingFact(current);
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID))
                .thenReturn(List.of())
                .thenReturn(List.of(saved));
        when(memories.markSuperseded(current.id(), USER_ID)).thenReturn(1);
        when(memories.save(any(Memory.class))).thenReturn(saved);

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.beverage", "不喜欢咖啡，喜欢茶",
                        source, true
                )
        ));

        ArgumentCaptor<Memory> inserted = ArgumentCaptor.forClass(Memory.class);
        InOrder writes = inOrder(memories, indexTasks);
        writes.verify(memories).markSuperseded(current.id(), USER_ID);
        writes.verify(indexTasks).enqueue(USER_ID, current.id(), current.version() + 1);
        writes.verify(memories).save(inserted.capture());
        writes.verify(indexTasks).enqueue(USER_ID, saved.id(), saved.version());
        assertEquals("不喜欢咖啡，喜欢茶", inserted.getValue().content());
        assertEquals(Long.valueOf(SOURCE_ID), inserted.getValue().sourceMessageId());
        assertEquals(source, inserted.getValue().evidence());
        assertEquals("active", inserted.getValue().status());
        assertEquals(Long.valueOf(1L), inserted.getValue().version());
        assertNull(inserted.getValue().id());
        assertEquals(List.of(saved), result);
    }

    @Test
    void doesNotLetAnOlderMessageReplaceANewerChatMemory() {
        String source = "以后我改喝咖啡";
        prepareSource(source);
        prepareExistingFact(memory(
                22L, "preference", "preference.beverage", "喝茶",
                SOURCE_ID + 1, "active"
        ));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.beverage", "喝咖啡", source, true
                )
        ));

        assertTrue(result.isEmpty());
        assertNoMemoryChanges();
    }

    @Test
    void allowsALaterMessageToReplaceManualMemory() {
        String source = "以后回答详细一点";
        prepareSource(source);
        Memory current = memory(
                22L, "preference", "preference.reply_style", "简洁", null,
                "active", CREATED_AT.minusMinutes(1)
        );
        prepareExistingFact(current);
        Memory saved = memory(
                29L, "preference", "preference.reply_style", "详细", SOURCE_ID, "active"
        );
        when(memories.markSuperseded(current.id(), USER_ID)).thenReturn(1);
        when(memories.save(any(Memory.class))).thenReturn(saved);

        service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.reply_style", "详细", source, true
                )
        ));

        InOrder writes = inOrder(memories, indexTasks);
        writes.verify(memories).markSuperseded(current.id(), USER_ID);
        writes.verify(indexTasks).enqueue(USER_ID, current.id(), current.version() + 1);
        writes.verify(memories).save(any(Memory.class));
        writes.verify(indexTasks).enqueue(USER_ID, saved.id(), saved.version());
    }

    @Test
    void doesNotLetAnEarlierMessageReplaceLaterManualMemory() {
        String source = "以后回答详细一点";
        prepareSource(source);
        prepareExistingFact(memory(
                22L, "preference", "preference.reply_style", "简洁", null,
                "active", CREATED_AT.plusMinutes(1)
        ));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.reply_style", "详细", source, true
                )
        ));

        assertTrue(result.isEmpty());
        assertNoMemoryChanges();
    }

    @Test
    void doesNotReplaceManualMemoryWhenSourceTimeIsEqual() {
        String source = "以后回答详细一点";
        prepareSource(source);
        prepareExistingFact(memory(
                22L, "preference", "preference.reply_style", "简洁", null,
                "active", CREATED_AT
        ));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.reply_style", "详细", source, true
                )
        ));

        assertTrue(result.isEmpty());
        assertNoMemoryChanges();
    }

    @Test
    void doesNotCreateHistoryForAnExplicitUpdateWithTheSameValue() {
        String source = "以后仍然回答简洁一点";
        prepareSource(source);
        prepareExistingFact(memory(
                22L, "preference", "preference.reply_style", "简洁", 17L, "active"
        ));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft(
                        "preference", "preference.reply_style", "简洁", source, true
                )
        ));

        assertTrue(result.isEmpty());
        assertNoMemoryChanges();
    }

    @Test
    void refusesToInsertWhenTheOldMemoryWasNotSuperseded() {
        String source = "以后回答详细一点";
        prepareSource(source);
        Memory current = memory(
                22L, "preference", "preference.reply_style", "简洁", 17L, "active"
        );
        prepareExistingFact(current);
        when(memories.markSuperseded(current.id(), USER_ID)).thenReturn(0);

        assertThrows(
                IllegalStateException.class,
                () -> service.saveDraft(SOURCE_ID, List.of(
                        new MemoryDraft(
                                "preference", "preference.reply_style", "详细", source, true
                        )
                ))
        );
        verify(memories, never()).save(any(Memory.class));
    }

    @Test
    void propagatesAnInsertConflictAfterSupersedingTheOldMemory() {
        String source = "以后回答详细一点";
        prepareSource(source);
        Memory current = memory(
                22L, "preference", "preference.reply_style", "简洁", 17L, "active"
        );
        prepareExistingFact(current);
        when(memories.markSuperseded(current.id(), USER_ID)).thenReturn(1);
        DuplicateKeyException failure = new DuplicateKeyException("测试插入冲突");
        when(memories.save(any(Memory.class))).thenThrow(failure);

        MemoryConflictException exception = assertThrows(
                MemoryConflictException.class,
                () -> service.saveDraft(SOURCE_ID, List.of(
                        new MemoryDraft(
                                "preference", "preference.reply_style", "详细", source, true
                        )
                ))
        );

        // 验证运行时异常没有被吞掉；真实事务回滚仍需 MySQL 集成测试验证。
        assertSame(failure, exception.getCause());
    }

    @Test
    void rejectsDuplicateKeysBeforeAttemptingAnyMemoryWrite() {
        String source = "我以前喜欢咖啡，现在不喝咖啡了";
        prepareSource(source);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.saveDraft(SOURCE_ID, List.of(
                        new MemoryDraft(
                                "preference", "preference.beverage", "喜欢咖啡",
                                "我以前喜欢咖啡", false
                        ),
                        new MemoryDraft(
                                "preference", "preference.beverage", "不喝咖啡",
                                "现在不喝咖啡了", true
                        )
                ))
        );
        verifyNoInteractions(memories);
    }

    @Test
    void savesANewFactWithItsRealSourceAndNormalizedContent() {
        String source = "我叫小舟";
        prepareSource(source);
        Memory saved = memory(
                28L, "profile", "profile.name", "小舟", SOURCE_ID, "active"
        );
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID))
                .thenReturn(List.of())
                .thenReturn(List.of(saved));
        when(memories.findActiveByKeyForUpdate(USER_ID, "profile.name"))
                .thenReturn(Optional.empty());
        when(memories.save(any(Memory.class))).thenReturn(saved);

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft("profile", "profile.name", "  小舟  ", source, false)
        ));

        ArgumentCaptor<Memory> inserted = ArgumentCaptor.forClass(Memory.class);
        verify(memories).save(inserted.capture());
        verify(indexTasks).enqueue(USER_ID, saved.id(), saved.version());
        Memory row = inserted.getValue();
        assertNull(row.id());
        assertEquals(Long.valueOf(USER_ID), row.userId());
        assertEquals("profile.name", row.memoryKey());
        assertEquals("小舟", row.content());
        assertEquals(Long.valueOf(SOURCE_ID), row.sourceMessageId());
        assertEquals(source, row.evidence());
        assertEquals("active", row.status());
        assertEquals(Long.valueOf(1L), row.version());
        assertEquals(List.of(saved), result);
    }

    @Test
    void doesNotRecreateDeletedMemoryFromTheSameSource() {
        String source = "我叫小舟";
        prepareSource(source);
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID)).thenReturn(List.of(
                memory(28L, "profile", "profile.name", "小舟", SOURCE_ID, "deleted")
        ));

        List<Memory> result = service.saveDraft(SOURCE_ID, List.of(
                new MemoryDraft("profile", "profile.name", "小舟", source, false)
        ));

        assertTrue(result.isEmpty());
        verify(memories, never()).save(any(Memory.class));
    }

    @Test
    void refusesToSaveWithoutAnOwnedCompletedSourceMessage() {
        when(messages.findCompletedUserMessageForMemory(SOURCE_ID, USER_ID))
                .thenReturn(Optional.empty());

        assertThrows(
                IllegalArgumentException.class,
                () -> service.saveDraft(SOURCE_ID, List.of(
                        new MemoryDraft("profile", "profile.name", "小舟", "我叫小舟", false)
                ))
        );
        verifyNoInteractions(memories);
    }

    @Test
    void refusesToSaveWhenTheSourceConversationWasDeleted() {
        String source = "我叫小舟";
        prepareSource(source);
        when(conversations.findOwnedByIdForUpdate(CONVERSATION_ID, USER_ID))
                .thenReturn(Optional.of(conversation(true)));

        assertThrows(
                IllegalArgumentException.class,
                () -> service.saveDraft(SOURCE_ID, List.of(
                        new MemoryDraft("profile", "profile.name", "小舟", source, false)
                ))
        );
        verify(memories, never()).save(any(Memory.class));
    }

    private void prepareSource(String content) {
        Message source = new Message(
                SOURCE_ID, CONVERSATION_ID, "00000000-0000-0000-0000-000000000001",
                1L, "user", content, "completed", null, null,
                CREATED_AT, CREATED_AT
        );
        when(messages.findCompletedUserMessageForMemory(SOURCE_ID, USER_ID))
                .thenReturn(Optional.of(source));
        when(conversations.findOwnedByIdForUpdate(CONVERSATION_ID, USER_ID))
                .thenReturn(Optional.of(conversation(false)));
    }

    private Conversation conversation(boolean deleted) {
        return new Conversation(
                CONVERSATION_ID, USER_ID, "记忆测试会话", 3L,
                CREATED_AT, CREATED_AT, deleted
        );
    }

    private void prepareExistingFact(Memory current) {
        when(memories.findBySourceMessageIdForUpdate(USER_ID, SOURCE_ID)).thenReturn(List.of());
        when(memories.findActiveByKeyForUpdate(USER_ID, current.memoryKey()))
                .thenReturn(Optional.of(current));
    }

    private void assertNoMemoryChanges() {
        verify(memories, never()).markSuperseded(anyLong(), anyLong());
        verify(memories, never()).save(any(Memory.class));
    }

    private Memory memory(
            long id,
            String type,
            String key,
            String content,
            Long sourceId,
            String status
    ) {
        return memory(id, type, key, content, sourceId, status, CREATED_AT.minusDays(1));
    }

    private Memory memory(
            long id,
            String type,
            String key,
            String content,
            Long sourceId,
            String status,
            LocalDateTime createdAt
    ) {
        return new Memory(
                id, USER_ID, type, key, content, sourceId, "旧原话",
                status, 1L, createdAt, createdAt,
                "active".equals(status) ? key : null, null
        );
    }
}
