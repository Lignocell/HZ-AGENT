package com.hzagent.application.memory;

import com.hzagent.domain.conversation.MemoryExtractionTask;
import com.hzagent.infrastructure.database.conversation.MemoryExtractionTaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 管理提取记忆任务
 */
@Service
public class MemoryExtractionTaskService {
    private static final long LOCAL_USER_ID = 1L;
    private static final int MAX_RETRY_COUNT = 3;
    private static final int INTERVAL_TIME_SECONDES = 5;

    private final MemoryExtractionTaskRepository taskRepository;
    private final MemorySettingService settingService;

    public MemoryExtractionTaskService(MemoryExtractionTaskRepository taskRepository, MemorySettingService settingService) {
        this.taskRepository = taskRepository;
        this.settingService = settingService;
    }

    //查询已经到执行时间的任务，将状态改为running
    @Transactional
    public Optional<MemoryExtractionTask> checkTasksTime() {
        if (!settingService.isAutoExtractionEnabled()) return Optional.empty();
        Optional<MemoryExtractionTask> ready = taskRepository.findNextReady(LOCAL_USER_ID);
        if (ready.isEmpty()) {
            return Optional.empty();
        }
        MemoryExtractionTask task = ready.get();
        int changed = taskRepository.markRunning(task.id(), LOCAL_USER_ID);
        if (changed != 1) {
            return Optional.empty();
        }
        //查询消息源
        MemoryExtractionTask running = taskRepository.findById(task.id()).orElseThrow(() -> new RuntimeException("领取任务后未找到任务记录"));
        return Optional.of(running);
    }

    //抽取和保存正常结束
    @Transactional
    public void succeed(Long taskId) {
        taskRepository.markSucceeded(taskId, LOCAL_USER_ID);
    }

    //执行失败确定重试流程还是结束
    @Transactional
    public void retryOrFail(MemoryExtractionTask task, String errorCode) {
        //达到重试次数最多
        if (task.retryCount() >= MAX_RETRY_COUNT) {
            taskRepository.markFailed(task.id(), LOCAL_USER_ID, errorCode);
            return;
        }
        int nextRetryCount = task.retryCount() + 1;
        int intervalSeconds = INTERVAL_TIME_SECONDES * nextRetryCount;  //每次重试在上次的基础上加一个基数
        taskRepository.scheduleRetry(task.id(), LOCAL_USER_ID, nextRetryCount, intervalSeconds, errorCode);
    }

    //模型繁忙，不增加重试次数
    @Transactional
    public void responseBusy(MemoryExtractionTask task) {
        taskRepository.scheduleRetry(task.id(), LOCAL_USER_ID, task.retryCount(), INTERVAL_TIME_SECONDES, null);
    }

    @Transactional
    public int restartTasks() {
        return taskRepository.restartTasks(LOCAL_USER_ID);
    }
}
