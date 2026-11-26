package com.hzagent.application.memory;

import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.memory.Memory;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


import java.util.List;
import java.util.Optional;
import com.hzagent.application.memory.extraction.MemoryDraftValidator;
import com.hzagent.application.memory.extraction.MemoryExtractionResult;

@Service
public class MemoryService {
    private static final long LOCAL_USER_ID = 1;


    private final MemoryRepository memoryRepository;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final MemoryDraftValidator memoryDraftValidator;
    private final MemoryIndexTaskRepository memoryIndexTaskRepository;

    public MemoryService(MemoryRepository memoryRepository, MessageRepository messageRepository, ConversationRepository conversationRepository, MemoryIndexTaskRepository memoryIndexTaskRepository) {
        this.memoryRepository = memoryRepository;
        this.messageRepository = messageRepository;
        this.conversationRepository = conversationRepository;
        this.memoryIndexTaskRepository = memoryIndexTaskRepository;
        this.memoryDraftValidator = new MemoryDraftValidator();
    }

    //校验参数--保存--重新读取数据库字段
    @Transactional
    public Memory createMemory(String type, String memoryKey, String content) {
        //统一换行格式化
        String normalizedContent = MemoryRules.validateAndNormalize(type, memoryKey, content);
        Memory memory = new Memory(null, LOCAL_USER_ID, type, memoryKey, normalizedContent, null, null, "active", 1L, null, null, null, null);
        Memory saved;
        try {
            saved = memoryRepository.save(memory);
        } catch (DuplicateKeyException exception) {
            throw new MemoryConflictException("该字段已有记忆，或相同事件已存在，请查看已有记录", exception);
        }
        Memory savedMemory = memoryRepository.findByIdAndUserId(saved.id(), LOCAL_USER_ID).orElseThrow(() -> new IllegalStateException("记忆保存后读取失败"));
        memoryIndexTaskRepository.enqueue(LOCAL_USER_ID, savedMemory.id(), savedMemory.version());
        return savedMemory;
    }

    //管理页面需要查看有效、待确认记忆和历史记录
    public List<Memory> listMemories() {
        return memoryRepository.findByUserId(LOCAL_USER_ID);
    }

    //查询时同时进行鉴权
    public Optional<Memory> findOwnedMemory(Long id) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException("记忆编号必须大于0");
        }
        return memoryRepository.findByIdAndUserId(id, LOCAL_USER_ID);
    }

    @Transactional
    public boolean deleteMemory(Long id) {
        if (findOwnedMemory(id).isEmpty()) {
            return false;
        }
        memoryRepository.softDeleteById(id, LOCAL_USER_ID);
        memoryRepository.findByIdAndUserId(id, LOCAL_USER_ID)
                .ifPresent(deleted->memoryIndexTaskRepository.enqueue(LOCAL_USER_ID, deleted.id(), deleted.version()));
        return true;
    }

    public List<Memory> listActiveContextMemories() {
        return memoryRepository.findActiveByKeys(LOCAL_USER_ID, MemoryRules.supportedKeys());
    }

    //AI提取的草稿核对后存入数据库
    @Transactional
    public List<Memory> saveDraft(Long sourceMessageId, List<MemoryDraft> drafts) {
        if (sourceMessageId == null || sourceMessageId <= 0) {
            throw new IllegalArgumentException("消息来源编号必须大于0");
        }
        //查询id来源消息
        Message source = messageRepository.findCompletedUserMessageForMemory(sourceMessageId, LOCAL_USER_ID)
                .orElseThrow(() -> new IllegalArgumentException("来源消息不存在，不属于当前用户或者对应聊天还未完成"));
        //使用数据库原文校验
        List<MemoryDraft> validated = memoryDraftValidator.validate(new MemoryExtractionResult(drafts), source.content());
        if (validated.isEmpty()) {
            return List.of();
        }
        //确认会话还存在并锁住
        conversationRepository.findOwnedByIdForUpdate(source.conversationId(), LOCAL_USER_ID)
                .filter(conversation -> !conversation.deleted())
                .orElseThrow(() -> new IllegalArgumentException("来源会话已删除"));
        if (!memoryRepository.findBySourceMessageIdForUpdate(LOCAL_USER_ID, source.id()).isEmpty()) {
            return List.of();
        }
        try {
            for (MemoryDraft draft : validated) {
                if ("event".equals(draft.type())) {
                    //如果文本记忆已存在，就不再插入
                    if (memoryRepository.findActiveEventByContentForUpdate(LOCAL_USER_ID, draft.content()).isPresent()) {
                        continue;
                    }
                } else {
                    //如果存在相同的Key
                    Optional<Memory> existing = memoryRepository.findActiveByKeyForUpdate(LOCAL_USER_ID, draft.memoryKey());
                    if (existing.isPresent()) {
                        Memory currentMemory = existing.get();
                        //如果内容没有变
                        if (currentMemory.content().equals(draft.content())) {
                            continue;
                        }
                        //如果没有明确的更新要求，不更新
                        if (!draft.explicitUpdate() || !isNewMemory(source, currentMemory)) {
                            continue;
                        }
                        int changed = memoryRepository.markSuperseded(currentMemory.id(), LOCAL_USER_ID);
                        if (changed != 1) {
                            throw new IllegalStateException("记忆状态更新失败，本次更新未完成");
                        }
                        memoryIndexTaskRepository.enqueue(LOCAL_USER_ID, currentMemory.id(), currentMemory.version()+1);
                    }
                }
                Memory saved=memoryRepository.save(new Memory(
                        null,
                        LOCAL_USER_ID,
                        draft.type(),
                        draft.memoryKey(),
                        draft.content(),
                        source.id(),
                        draft.evidence(),
                        "active",
                        1L,
                        null,
                        null,
                        null,
                        null
                ));
                memoryIndexTaskRepository.enqueue(LOCAL_USER_ID, saved.id(), saved.version());
            }
        } catch (DuplicateKeyException exception) {
            throw new MemoryConflictException("已有有效记忆与草稿冲突，本批结果未保存", exception);
        }
        //重新从数据库中取出
        return memoryRepository.findBySourceMessageIdForUpdate(LOCAL_USER_ID, source.id());
    }

    @Transactional(readOnly = true)
    public Optional<Conversation> findSourceConversation(Long memoryId) {
        return findOwnedMemory(memoryId)
                .map(Memory::sourceMessageId)
                .flatMap(messageRepository::findById)
                .flatMap(message -> conversationRepository.findByIdAndUserIdAndDeletedFalse(message.conversationId(), LOCAL_USER_ID));
    }

    //判断先后记忆，防止AI将旧记忆重新拿出来使用
    private boolean isNewMemory(Message newMessage, Memory currentMemory) {
        if (currentMemory.sourceMessageId() != null) {
            //直接比较编号
            return newMessage.id() > currentMemory.sourceMessageId();
        }
        //如果是用户手动添加的记忆，那么不存在源消息ID，那么需要比较创建时间
        return newMessage.createdAt().isAfter(currentMemory.createdAt());
    }

}
