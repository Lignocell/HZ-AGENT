package com.hzagent.application.memory.extraction;

import com.hzagent.application.model.ModelBusyException;
import com.hzagent.domain.memory.MemoryExtractionTask;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;
import com.hzagent.domain.memory.Memory;

@Component
public class MemoryExtractionWorker {

    private static final Logger log = LoggerFactory.getLogger(MemoryExtractionWorker.class);
    private final MemoryExtractionService extractionService;
    private final MemoryExtractionTaskService taskService;

    public MemoryExtractionWorker(MemoryExtractionService extractionService, MemoryExtractionTaskService taskService) {
        this.extractionService = extractionService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelay = 1000, scheduler = "memoryExtractionScheduler")  //隔1s执行一次Schedular
    public void runNext() {
        Optional<MemoryExtractionTask> due = taskService.claimNextReadyTask();
        if (due.isEmpty()) {
            return;
        }
        MemoryExtractionTask task = due.get();
        try {
            extractionService.extractAndSave(task.sourceMessageId());
        } catch (ModelBusyException e) {
            taskService.rescheduleAfterModelBusy(task);
            return;
        } catch (RuntimeException exception) {
            taskService.retryOrFail(task, "EXTRACTION_FAILED");
            log.warn("Memory extraction failed: taskId={}, sourceMessageId={}, errorType={}",
                    task.id(), task.sourceMessageId(), exception.getClass().getSimpleName());
            return;
        }
        taskService.succeed(task.id());
    }

    //重启
    @PostConstruct
    public void recover() {
        int recovered = taskService.recoverInterruptedTasks();
        log.info("Recovered unfinished memory extraction tasks: count={}", recovered);
    }

}
