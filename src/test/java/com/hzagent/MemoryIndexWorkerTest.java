package com.hzagent;

import com.hzagent.application.memory.*;
import com.hzagent.domain.memory.Memory;
import com.hzagent.domain.memory.MemoryIndexTask;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockMakers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.memory.vector.MemoryIndexTaskService;
import com.hzagent.application.memory.vector.MemoryIndexWorker;
import com.hzagent.application.memory.vector.MemoryVectorRecord;
import com.hzagent.application.memory.vector.MemoryVectorStore;

class MemoryIndexWorkerTest {

    private static final long USER_ID = 1L;
    private static final String EMBEDDING_VERSION = "embeddinggemma-v1";
    private static final float[] DOC_VECTOR = new float[]{0.2f, 0.4f, 0.6f};

    private final MemoryIndexTaskRepository taskRepository = mock(
            MemoryIndexTaskRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryRepository memoryRepository = mock(
            MemoryRepository.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final EmbeddingClient embeddingClient = mock(
            EmbeddingClient.class, withSettings().mockMaker(MockMakers.PROXY)
    );
    private final MemoryVectorStore vectorStore = mock(
            MemoryVectorStore.class, withSettings().mockMaker(MockMakers.PROXY)
    );

    private final MemoryIndexTaskService taskService = new MemoryIndexTaskService(taskRepository);
    private final MemoryIndexWorker worker = new MemoryIndexWorker(
            taskService, memoryRepository, embeddingClient, vectorStore
    );

    @Test
    void syncsActiveMemoryToVectorStoreAndMarksSucceeded() {
        MemoryIndexTask task = pendingTask(100L, 10L, 1L, 0);
        claimTask(task);
        Memory active = memory(10L, "event", null, "下周三去参加后端面试", "active", 1L);
        when(memoryRepository.findByIdAndUserId(10L, USER_ID)).thenReturn(Optional.of(active));
        when(embeddingClient.embedDocument(active.content())).thenReturn(DOC_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);

        worker.runNext();

        ArgumentCaptor<MemoryVectorRecord> captor = ArgumentCaptor.forClass(MemoryVectorRecord.class);
        verify(vectorStore).ensureCollection();
        verify(vectorStore).updateMemory(captor.capture());
        assertEquals(10L, captor.getValue().memoryId());
        assertEquals(1L, captor.getValue().version());
        assertEquals(EMBEDDING_VERSION, captor.getValue().embeddingVersion());
        assertArrayEquals(DOC_VECTOR, captor.getValue().vector());
        verify(taskRepository).markSucceeded(100L, USER_ID);
    }

    @Test
    void deletesInactiveMemoryFromVectorStoreAndMarksSucceeded() {
        MemoryIndexTask task = pendingTask(101L, 10L, 2L, 0);
        claimTask(task);
        Memory deleted = memory(10L, "event", null, "已删除记忆", "deleted", 2L);
        when(memoryRepository.findByIdAndUserId(10L, USER_ID)).thenReturn(Optional.of(deleted));

        worker.runNext();

        verify(vectorStore).ensureCollection();
        verify(vectorStore).deleteMemory(10L);
        verifyNoInteractions(embeddingClient);
        verify(taskRepository).markSucceeded(101L, USER_ID);
    }

    @Test
    void skipsStaleVersionTaskWithoutOverwritingNewerState() {
        MemoryIndexTask staleTask = pendingTask(102L, 10L, 1L, 0);
        claimTask(staleTask);
        Memory newer = memory(10L, "event", null, "已删除记忆", "deleted", 2L);
        when(memoryRepository.findByIdAndUserId(10L, USER_ID)).thenReturn(Optional.of(newer));

        worker.runNext();

        verifyNoInteractions(embeddingClient);
        verifyNoInteractions(vectorStore);
        verify(taskRepository).markSucceeded(102L, USER_ID);
    }

    @Test
    void schedulesRetryAndMarksFailedAfterMaxRetries() {
        MemoryIndexTask firstAttempt = pendingTask(103L, 20L, 1L, 0);
        claimTask(firstAttempt);
        Memory active = memory(20L, "event", null, "重试测试记忆", "active", 1L);
        when(memoryRepository.findByIdAndUserId(20L, USER_ID)).thenReturn(Optional.of(active));
        when(embeddingClient.embedDocument(active.content()))
                .thenThrow(new IllegalStateException("Ollama embed down"));

        worker.runNext();

        verify(taskRepository).scheduleRetry(103L, USER_ID, 1, 5, "INDEX_SYNC_FAILED");
        verify(taskRepository, never()).markSucceeded(103L, USER_ID);

        MemoryIndexTask finalAttempt = pendingTask(104L, 20L, 1L, 3);
        claimTask(finalAttempt);

        worker.runNext();

        verify(taskRepository).markFailed(104L, USER_ID, "INDEX_SYNC_FAILED");
    }

    @Test
    void recoversRunningTasksOnStartup() {
        when(taskRepository.resetRunningTasksToPending(USER_ID)).thenReturn(2);

        worker.recover();

        verify(taskRepository).resetRunningTasksToPending(USER_ID);
    }

    @Test
    void rebuildsAllActiveMemoriesForLocalUser() {
        Memory m1 = memory(1L, "profile", "profile.name", "小舟", "active", 1L);
        Memory m2 = memory(2L, "event", null, "准备后端面试", "active", 1L);
        when(memoryRepository.findActiveByUserId(USER_ID)).thenReturn(List.of(m1, m2));
        when(embeddingClient.embedDocument(anyString())).thenReturn(DOC_VECTOR);
        when(embeddingClient.modelVersion()).thenReturn(EMBEDDING_VERSION);

        int count = worker.rebuildAllMemoryVectors();

        assertEquals(2, count);
        verify(vectorStore).ensureCollection();
        verify(vectorStore, times(2)).updateMemory(any(MemoryVectorRecord.class));
    }

    private void claimTask(MemoryIndexTask task) {
        when(taskRepository.findNextReady(USER_ID)).thenReturn(Optional.of(task));
        when(taskRepository.markRunning(task.id(), USER_ID)).thenReturn(1);
        MemoryIndexTask running = new MemoryIndexTask(
                task.id(), task.userId(), task.memoryId(), task.memoryVersion(),
                "running", task.retryCount(), task.intervalTime(), null,
                task.createdAt(), task.updatedAt()
        );
        when(taskRepository.findById(task.id())).thenReturn(Optional.of(running));
    }

    private MemoryIndexTask pendingTask(long id, long memoryId, long version, int retryCount) {
        LocalDateTime now = LocalDateTime.of(2026, 11, 24, 10, 0);
        return new MemoryIndexTask(id, USER_ID, memoryId, version, "pending", retryCount, 0, null, now, now);
    }

    private Memory memory(long id, String type, String key, String content, String status, long version) {
        return new Memory(
                id, USER_ID, type, key, content,
                null, null, status, version,
                null, null, "active".equals(status) ? key : null, null
        );
    }
}
