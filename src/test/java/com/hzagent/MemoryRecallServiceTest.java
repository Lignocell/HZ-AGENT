package com.hzagent;

import com.hzagent.application.memory.*;
import com.hzagent.domain.memory.Memory;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.memory.vector.MemoryRecallService;
import com.hzagent.application.memory.vector.MemorySearchHit;
import com.hzagent.application.memory.vector.MemoryVectorStore;

class MemoryRecallServiceTest {

    private static final long USER_ID = 1L;
    private static final String EMBEDDING_VERSION = "embeddinggemma-v1";
    private static final float[] QUERY_VECTOR = new float[]{0.1f, 0.2f, 0.3f};

    private final MemoryRepository memoryRepository = mock(
            MemoryRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MessageRepository messageRepository = mock(
            MessageRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final ConversationRepository conversationRepository = mock(
            ConversationRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryIndexTaskRepository indexTaskRepository = mock(
            MemoryIndexTaskRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final EmbeddingClient embeddingClient = mock(
            EmbeddingClient.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryVectorStore vectorStore = mock(
            MemoryVectorStore.class, withSettings().mockMaker(MockMakers.PROXY)
    );

    private final MemoryService memoryService = new MemoryService(
            memoryRepository, messageRepository, conversationRepository, indexTaskRepository
    );
    private final MemoryRecallService recallService = new MemoryRecallService(
            memoryService, memoryRepository, embeddingClient, vectorStore
    );

    @Test
    void combinesProfileWithSemanticRecallsAndDeduplicatesProfileIds() {
        Memory profile = activeMemory(1L, "preference", "preference.beverage", "喜欢喝拿铁", 1L);
        Memory eventA = activeMemory(5L, "event", null, "下周三参加后端面试", 1L);
        Memory eventB = activeMemory(8L, "event", null, "最近在刷热题100", 1L);

        when(memoryRepository.findActiveByKeys(eq(USER_ID), anyCollection()))
                .thenReturn(List.of(profile));
        when(embeddingClient.embedQuery("下周面试喝点什么提神")).thenReturn(QUERY_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);
        when(vectorStore.searchMemory(USER_ID, QUERY_VECTOR, EMBEDDING_VERSION, 6, 0.35f))
                .thenReturn(List.of(
                        new MemorySearchHit(5L, 1L, 0.62f),
                        new MemorySearchHit(1L, 1L, 0.55f),
                        new MemorySearchHit(8L, 1L, 0.41f)
                ));
        when(memoryRepository.findActiveByIds(List.of(5L, 8L), USER_ID))
                .thenReturn(List.of(eventB, eventA));

        List<Memory> result = recallService.recallMemory("下周面试喝点什么提神");

        assertEquals(List.of(1L, 5L, 8L), result.stream().map(Memory::id).toList());
    }

    @Test
    void blocksDeletedSupersededAndStaleVersionMemoriesViaMysqlRecheck() {
        Memory profile = activeMemory(1L, "profile", "profile.name", "小舟", 1L);
        Memory staleInQdrant = activeMemory(12L, "event", null, "更新后的事件", 2L);
        Memory validEvent = activeMemory(13L, "event", null, "有效事件记忆", 2L);

        when(memoryRepository.findActiveByKeys(eq(USER_ID), anyCollection()))
                .thenReturn(List.of(profile));
        when(embeddingClient.embedQuery("查询测试")).thenReturn(QUERY_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);
        when(vectorStore.searchMemory(USER_ID, QUERY_VECTOR, EMBEDDING_VERSION, 6, 0.35f))
                .thenReturn(List.of(
                        new MemorySearchHit(10L, 1L, 0.80f), // 已在 MySQL 删除
                        new MemorySearchHit(11L, 1L, 0.75f), // 已在 MySQL 被覆盖
                        new MemorySearchHit(12L, 1L, 0.70f), // Qdrant 版本滞后于 MySQL (1 != 2)
                        new MemorySearchHit(13L, 2L, 0.65f)  // 状态有效且版本一致
                ));
        when(memoryRepository.findActiveByIds(List.of(10L, 11L, 12L, 13L), USER_ID))
                .thenReturn(List.of(staleInQdrant, validEvent));

        List<Memory> result = recallService.recallMemory("查询测试");

        assertEquals(List.of(1L, 13L), result.stream().map(Memory::id).toList());
    }

    @Test
    void preservesSimilarityOrderAndCapsSemanticRecallsAtThree() {
        when(memoryRepository.findActiveByKeys(eq(USER_ID), anyCollection()))
                .thenReturn(List.of());
        when(embeddingClient.embedQuery("排序和截断测试")).thenReturn(QUERY_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);
        when(vectorStore.searchMemory(USER_ID, QUERY_VECTOR, EMBEDDING_VERSION, 6, 0.35f))
                .thenReturn(List.of(
                        new MemorySearchHit(50L, 1L, 0.85f),
                        new MemorySearchHit(10L, 1L, 0.78f),
                        new MemorySearchHit(40L, 1L, 0.66f),
                        new MemorySearchHit(20L, 1L, 0.55f),
                        new MemorySearchHit(30L, 1L, 0.45f)
                ));
        // MySQL 按主键升序返回，模拟与相似度顺序不一致的情况
        when(memoryRepository.findActiveByIds(List.of(50L, 10L, 40L, 20L, 30L), USER_ID))
                .thenReturn(List.of(
                        activeMemory(10L, "event", null, "记忆10", 1L),
                        activeMemory(20L, "event", null, "记忆20", 1L),
                        activeMemory(30L, "event", null, "记忆30", 1L),
                        activeMemory(40L, "event", null, "记忆40", 1L),
                        activeMemory(50L, "event", null, "记忆50", 1L)
                ));

        List<Memory> result = recallService.recallMemory("排序和截断测试");

        assertEquals(List.of(50L, 10L, 40L), result.stream().map(Memory::id).toList());
    }

    @Test
    void degradesGracefullyToProfileOnlyWhenEmbeddingOrVectorStoreFails() {
        Memory profile = activeMemory(1L, "profile", "profile.occupation", "大三计算机专业学生", 1L);
        when(memoryRepository.findActiveByKeys(eq(USER_ID), anyCollection()))
                .thenReturn(List.of(profile));

        when(embeddingClient.embedQuery("embedding挂了"))
                .thenThrow(new IllegalStateException("Ollama embed timeout"));
        List<Memory> afterEmbedFailure = recallService.recallMemory("embedding挂了");
        assertEquals(List.of(profile), afterEmbedFailure);

        when(embeddingClient.embedQuery("qdrant挂了")).thenReturn(QUERY_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);
        when(vectorStore.searchMemory(USER_ID, QUERY_VECTOR, EMBEDDING_VERSION, 6, 0.35f))
                .thenThrow(new IllegalStateException("Qdrant unavailable"));
        List<Memory> afterQdrantFailure = recallService.recallMemory("qdrant挂了");
        assertEquals(List.of(profile), afterQdrantFailure);
    }

    private Memory activeMemory(long id, String type, String key, String content, long version) {
        return new Memory(
                id, USER_ID, type, key, content,
                null, null, "active", version,
                null, null, key, null
        );
    }
}
