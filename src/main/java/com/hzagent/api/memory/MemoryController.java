package com.hzagent.api.memory;

import com.hzagent.api.conversation.ConversationVO;
import com.hzagent.application.memory.*;

import com.hzagent.application.model.ModelBusyException;
import com.hzagent.application.model.ModelInvocationException;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.memory.Memory;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import com.hzagent.application.memory.extraction.MemoryExtractionResult;
import com.hzagent.application.memory.extraction.MemoryExtractionService;
import com.hzagent.application.memory.vector.MemoryIndexWorker;

@RestController
@RequestMapping("/api/memories")
public class MemoryController {
    private final MemoryService memoryService;
    private final MemoryExtractionService memoryExtractionService;
    private final MemoryIndexWorker memoryIndexWorker;

    public MemoryController(MemoryService memoryService, MemoryExtractionService memoryExtractionService, MemoryIndexWorker memoryIndexWorker) {
        this.memoryService = memoryService;
        this.memoryExtractionService = memoryExtractionService;
        this.memoryIndexWorker = memoryIndexWorker;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public MemoryVO create(@Valid @RequestBody CreateMemoryDTO input) {
        String content = "event".equals(input.type()) ? input.content() : input.memoryValue();
        Memory memory = memoryService.createMemory(input.type(), input.memoryKey(), content);
        return MemoryVO.from(memory);
    }

    @GetMapping
    public List<MemoryVO> list() {
        return memoryService.listMemories().stream().map(MemoryVO::from).toList();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handlerInvalidInput(IllegalArgumentException e) {
        return Map.of("code", "INVALID_MEMORY_INPUT", "message", e.getMessage());
    }

    @ExceptionHandler(MemoryConflictException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> handleConflict(MemoryConflictException exception) {
        return Map.of("code", "MEMORY_CONFLICT", "message", exception.getMessage());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") Long id) {
        if (!memoryService.deleteMemory(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记忆不存在");
        }
    }

    @PostMapping("/extract-preview")
    public MemoryExtractionResult extractPreview(@Valid @RequestBody MemoryExtractionDTO input) {
        return new MemoryExtractionResult(memoryExtractionService.extract(input.message()));
    }

    //如果AI正在响应
    @ExceptionHandler(ModelBusyException.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    public Map<String, String> handleModelBusy(ModelBusyException exception) {
        return Map.of("code", "MODEL_BUSY", "message", exception.getMessage());
    }

    //AI调用失败
    @ExceptionHandler(ModelInvocationException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> handleExtractionFailure(ModelInvocationException exception) {
        return Map.of("code", "MEMORY_EXTRACTION_FAILED", "message", exception.getMessage());
    }

    @PostMapping("/extract-from-message/{messageId}")
    public List<MemoryVO> extractFromMessage(@PathVariable("messageId") Long messageId) {
        //从List<Memory>逐个处理列表，然后把每个Memory转换成MemoryView，然后把结果收集为列表
        return memoryExtractionService.extractAndSave(messageId).stream().map(MemoryVO::from).toList();
    }

    @GetMapping("/{id}/source")
    public ConversationVO source(@PathVariable("id") Long id) {
        Conversation conversation = memoryService.findSourceConversation(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "来源对话不可用"));

        return new ConversationVO(
                conversation.id(),
                conversation.title(),
                conversation.createdAt().toInstant(ZoneOffset.UTC),
                conversation.updatedAt().toInstant(ZoneOffset.UTC)
        );
    }

    @PostMapping("/reindex")
    public Map<String, Integer> rebuildIndex() {
        int indexCount = memoryIndexWorker.rebuildAllMemoryVectors();
        return Map.of("indexCount", indexCount);
    }
}

