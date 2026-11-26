package com.hzagent.application.memory.vector;


import com.hzagent.domain.memory.MemoryIndexTask;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
public class MemoryIndexTaskService {
    private static final long LOCAL_USER_ID = 1L;
    private static final int MAX_RETRY_COUNT = 3;
    private static final int INTERVAL_TIME_SECONDS = 5;

    private final MemoryIndexTaskRepository memoryIndexTaskRepository;

    public MemoryIndexTaskService(MemoryIndexTaskRepository memoryIndexTaskRepository) {
        this.memoryIndexTaskRepository = memoryIndexTaskRepository;
    }

    //进入任务列后将任务状态置为running
    @Transactional
    public Optional<MemoryIndexTask> claimNextReadyTask() {
        Optional<MemoryIndexTask> ready = memoryIndexTaskRepository.findNextReady(LOCAL_USER_ID);
        if (ready.isEmpty()) {
            return Optional.empty();
        }
        MemoryIndexTask task = ready.get();
        int changed = memoryIndexTaskRepository.markRunning(task.id(), LOCAL_USER_ID);
        if (changed != 1) {
            return Optional.empty();
        }
        MemoryIndexTask running = memoryIndexTaskRepository.findById(task.id()).orElseThrow(() -> new IllegalStateException("领取到索引任务后未找到任务记录"));
        return Optional.of(running);
    }

    @Transactional
    public void succeed(Long taskId) {
        memoryIndexTaskRepository.markSucceeded(taskId, LOCAL_USER_ID);
    }

    //执行失败确定重试流程还是结束
    @Transactional
    public void retryOrFail(MemoryIndexTask task, String errorCode) {
        if (task.retryCount() >= MAX_RETRY_COUNT) {
            memoryIndexTaskRepository.markFailed(task.id(), LOCAL_USER_ID, errorCode);
            return;
        }
        int nextRetryCount = task.retryCount() + 1;
        int intervalSeconds = INTERVAL_TIME_SECONDS * nextRetryCount;
        memoryIndexTaskRepository.scheduleRetry(task.id(), LOCAL_USER_ID, nextRetryCount, intervalSeconds, errorCode);
    }

    @Transactional
    public int recoverInterruptedTasks() {
        return memoryIndexTaskRepository.resetRunningTasksToPending(LOCAL_USER_ID);
    }
}
