package com.hzagent.application.memory;


import com.hzagent.domain.conversation.Memory;
import com.hzagent.domain.conversation.MemoryIndexTask;
import com.hzagent.infrastructure.database.conversation.MemoryRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
public class MemoryIndexWorker {
    private static final Logger log = LoggerFactory.getLogger(MemoryIndexWorker.class);
    private static final long LOCAL_USER_ID = 1L;
    private final MemoryIndexTaskService taskService;
    private final MemoryRepository memoryRepository;
    private final EmbeddingClient embeddingClient;
    private final MemoryVectorStore vectorStore;

    public MemoryIndexWorker(MemoryIndexTaskService taskService, MemoryRepository memoryRepository, EmbeddingClient embeddingClient, MemoryVectorStore vectorStore) {
        this.taskService = taskService;
        this.memoryRepository = memoryRepository;
        this.embeddingClient = embeddingClient;
        this.vectorStore = vectorStore;
    }

    @Scheduled(fixedDelay = 1000, scheduler = "memoryIndexScheduler")
    public void runNext() {
        Optional<MemoryIndexTask> due = taskService.checkTasksTime();
        if (due.isEmpty()) {
            return;
        }
        MemoryIndexTask task = due.get();
        try {
            syncTask(task);
        } catch (RuntimeException e) {
            taskService.retryOrFail(task, "INDEX_SYNC_FAILED");
            log.warn("Memory index sync failed: taskId={}, memoryId={}, memoryVersion={}, errorType={}",
                    task.id(), task.memoryId(), task.memoryVersion(), e.getClass().getSimpleName());
            return;
        }
        taskService.succeed(task.id());
    }

    //根据MySQL的状态来确定是否写入Qdrant
    private void syncTask(MemoryIndexTask task) {
        Optional<Memory> currentOpt = memoryRepository.findMemoryByIdAndUserId(task.memoryId(), task.userId());
        //如果MySQL是空的
        if (currentOpt.isEmpty()) {
            vectorStore.ensureCollection();
            vectorStore.deleteMemory(task.memoryId());
            return;
        }
        Memory current = currentOpt.get();
        //任务过期跳过
        if (current.version() > task.memoryVersion()) {
            log.debug("Skip stale memory index task: taskId={}, memoryId={}, taskVersion={}, currentVersion={}",
                    task.id(), task.memoryId(), task.memoryVersion(), current.version());
            return;
        }
        vectorStore.ensureCollection();
        if (!"active".equals(current.status())) {
            vectorStore.deleteMemory(current.id());
            return;
        }
        //算768维向量
        float[] vector = embeddingClient.embedDocument(current.content());
        vectorStore.updateMemory(new MemoryVectorRecord(
                current.id(),
                current.userId(),
                current.type(),
                current.version(),
                embeddingClient.modelVersion(),
                vector
        ));
    }

    @PostConstruct
    public void recover() {
        int recovered = taskService.restartTasks();
        log.info("Recovered unfinished memory index tasks: count={}", recovered);
    }

    //重建用户的所有有效记忆的向量索引
    public int rebuildAllMemoryVectors() {
        vectorStore.ensureCollection();
        List<Memory> activeMemories = memoryRepository.findActiveByUserId(LOCAL_USER_ID);
        int indexCount = 0;
        for (Memory memory : activeMemories) {
            float[] vector = embeddingClient.embedDocument(memory.content());
            vectorStore.updateMemory(new MemoryVectorRecord(
                    memory.id(),
                    memory.userId(),
                    memory.type(),
                    memory.version(),
                    embeddingClient.modelVersion(),
                    vector
            ));
            indexCount++;
        }
        log.info("Rebuilt memory vector index from MySQL: userId={}, indexedCount={}", LOCAL_USER_ID, indexCount);
        return indexCount;
    }
}
