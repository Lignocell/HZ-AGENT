package com.hzagent.application.conversation;

import com.hzagent.application.memory.MemorySettingService;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.ConversationTurn;
import com.hzagent.domain.memory.MemoryExtractionTask;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.hzagent.application.conversation.GenerationRegistrationResult.Status;


import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import com.hzagent.domain.memory.Memory;
import com.hzagent.infrastructure.database.memory.MemoryExtractionTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryIndexTaskRepository;
import com.hzagent.infrastructure.database.memory.MemoryRepository;

@Service
public class ConversationService {

    private static final long LOCAL_USER_ID = 1L;
    // MySQL TEXT 列最多保存 65535 字节
    private static final int MAX_CONTENT_UTF8_BYTES_LIMITED = 65_535;
    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    //未完成的任务上限
    private static final int MAX_UNFINISHED_EXTRACT_TASKS = 100;

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final MemoryRepository memoryRepository;
    private final MemoryExtractionTaskRepository memoryExtractionTaskRepository;
    private final MemorySettingService settingService;
    private final MemoryIndexTaskRepository memoryIndexTaskRepository;

    public ConversationService(ConversationRepository conversationRepository, MessageRepository messageRepository, MemoryRepository memoryRepository, MemoryExtractionTaskRepository memoryExtractionTaskRepository, MemorySettingService settingService, MemoryIndexTaskRepository memoryIndexTaskRepository) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.memoryRepository = memoryRepository;
        this.memoryExtractionTaskRepository = memoryExtractionTaskRepository;
        this.settingService = settingService;
        this.memoryIndexTaskRepository = memoryIndexTaskRepository;
    }

    //创建会话
    @Transactional  //事务
    public Conversation createConversation(String title) {
        Conversation conversation = new Conversation(null, LOCAL_USER_ID, title, 1L, null, null, false);
        Conversation save = conversationRepository.save(conversation);
        //查询数据库是否创建成功。
        return conversationRepository.findById(save.id()).orElseThrow(() -> new IllegalStateException("会话创建后读取失败"));
    }

    //列表
    public List<Conversation> listConversations(int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "updatedAt", "id"));
        return conversationRepository.findByUserIdAndDeletedFalse(LOCAL_USER_ID, pageRequest);
    }

    //删除
    @Transactional
    public ConversationDeletionResult deleteConversation(Long id) {
        if (conversationRepository.findOwnedByIdForUpdate(id, LOCAL_USER_ID).isEmpty()) {
            return ConversationDeletionResult.NOT_FOUND;
        }
        if (conversationRepository.countGeneratingMessages(id) > 0) {
            return ConversationDeletionResult.GENERATING;
        }
        //先删除提取记忆的任务
        memoryExtractionTaskRepository.cancelBySourceConversationId(id, LOCAL_USER_ID);
        memoryRepository.softDeleteBySourceConversationId(id, LOCAL_USER_ID);
        memoryIndexTaskRepository.enqueueForDeletedConversation(id, LOCAL_USER_ID);
        conversationRepository.deleteMessages(id);
        int deletedCount = conversationRepository.deleteOwnedById(id, LOCAL_USER_ID);
        if (deletedCount != 1) {  //删除失败，事务回滚
            throw new IllegalStateException("删除会话失败");
        }
        return ConversationDeletionResult.DELETED;
    }

    //读取消息历史
    @Transactional(readOnly = true)
    public Optional<List<Message>> listMessages(Long conversationId, Long beforeSequence, int limit) {
        //鉴权
        if (conversationRepository.findByIdAndUserIdAndDeletedFalse(conversationId, LOCAL_USER_ID).isEmpty()) {
            return Optional.empty();
        }
        //读取消息顺序号
        List<Message> messages;
        if (beforeSequence == null) {
            //首先先读取最近消息
            messages = messageRepository.findLatestByConversationId(conversationId, limit);
        } else {
            //如果存在顺序号
            messages = messageRepository.findByConversationIdBeforeSequence(conversationId, beforeSequence, limit);
        }
        //复制查询结果，由于顺序号查询是倒序查询，但是呈现则需要反转顺序号*
        List<Message> orderedMessages = new ArrayList<>(messages);
        Collections.reverse(orderedMessages);

        return Optional.of(orderedMessages);
    }

    //请求登记
    @Transactional
    public GenerationRegistrationResult registerGeneration(Long conversationId, UUID requestId, String message) {
        if (conversationId == null || conversationId <= 0 || requestId == null || message == null || message.isBlank() || message.length() > 2000) {
            throw new IllegalArgumentException("登记生成的参数不合法");
        }
        //寻找当前用户会话
        Optional<Conversation> owned = conversationRepository.findOwnedByIdForUpdate(conversationId, LOCAL_USER_ID);
        if (owned.isEmpty() || owned.get().deleted()) {
            return new GenerationRegistrationResult(Status.NOT_FOUND, null, null);
        }
        //先检查是否存在相同请求
        List<Message> existing = messageRepository.findByConversationIdAndRequestId(conversationId, requestId.toString());
        //先处理存在相同请求的问题
        if (!existing.isEmpty()) {
            Message existingUser = existing.stream()
                    .filter(item -> "user".equals(item.role()))  //filter是筛选器
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("没有找到用户消息"));
            Message existingAssistant = existing.stream()
                    .filter(item -> "assistant".equals(item.role()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("没有找到AI消息"));

            //检查同一请求编号是否对应相同的文字
            if (!existingUser.content().equals(message)) {
                return new GenerationRegistrationResult(Status.REQUEST_CONTENT_CONFLICT, existingUser, existingAssistant);
            }
            Status status = "generating".equals(existingAssistant.status()) ? Status.REQUEST_IN_PROGRESS : Status.REQUEST_FINISHED;
            return new GenerationRegistrationResult(status, existingUser, existingAssistant);
        }
        //检查会话中是否存在正在生成中的请求
        if (conversationRepository.countGeneratingMessages(conversationId) > 0) {
            return new GenerationRegistrationResult(Status.CONVERSATION_BUSY, null, null);
        }
        long userSequence = owned.get().nextSequence();
        long assistantSequence = Math.addExact(userSequence, 1L);  //防止溢出
        int updated = conversationRepository.advanceNextSequenceByTwo(conversationId, LOCAL_USER_ID, userSequence);
        if (updated != 1) {
            throw new IllegalStateException("会话顺序更新失败");
        }
        //如果不存在相同序号冲突，那么直接new
        Message userMessage = messageRepository.save(new Message(
                null,
                conversationId,
                requestId.toString(),
                userSequence,
                "user",
                message,
                "completed",
                null,
                null,
                null,
                LocalDateTime.now(ZoneOffset.UTC)
        ));

        Message assistantMessage = messageRepository.save(new Message(
                null,
                conversationId,
                requestId.toString(),
                assistantSequence,
                "assistant",
                "",
                "generating",
                null,
                null,
                null,
                null
        ));


        return new GenerationRegistrationResult(Status.REGISTERED, userMessage, assistantMessage);
    }

    //AI生成完成后的数据库更新
    @Transactional
    public GenerationCompletionResult completeGeneration(Long conversationId, UUID requestId, ModelGenerationResult result) {
        if (conversationId == null || conversationId <= 0 || requestId == null || result == null) {
            throw new IllegalArgumentException("缺少生成参数");
        }
        String model = result.model();
        String content = result.content();

        if (content == null || content.isBlank() || content.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_UTF8_BYTES_LIMITED
                || model == null || model.isBlank() || model.length() > 100) {
            throw new IllegalArgumentException("生成结果非法");
        }
        Optional<Conversation> owned = conversationRepository.findOwnedByIdForUpdate(conversationId, LOCAL_USER_ID);
        if (owned.isEmpty() || owned.get().deleted()) {
            return GenerationCompletionResult.NOT_FOUND;
        }
        //把一问一答两条消息全部取出放入thisMessages中
        List<Message> thisMessages = messageRepository.findByConversationIdAndRequestId(conversationId, requestId.toString());
        Optional<Message> assistant = thisMessages.stream().filter(item -> "assistant".equals(item.role())).findFirst();
        if (assistant.isEmpty()) {
            return GenerationCompletionResult.NOT_FOUND;
        }
        Message stored = assistant.get();
        //检查同一次生成结果是否已经保存
        if ("completed".equals(stored.status())) {
            boolean sameResult = content.equals(stored.content()) && model.equals(stored.model());
            return sameResult ? GenerationCompletionResult.ALREADY_COMPLETED : GenerationCompletionResult.STATE_CONFLICT;
        }
        // canceled、failed、interrupted 不能被覆盖。
        if (!"generating".equals(stored.status())) {
            return GenerationCompletionResult.STATE_CONFLICT;
        }
        //将ai消息更新到数据库
        int updated = messageRepository.markAssistantMessageCompleted(conversationId, requestId.toString(), content, model);
        if (updated == 0) {
            return GenerationCompletionResult.STATE_CONFLICT;
        }
        if (updated != 1) {
            throw new IllegalStateException("AI消息更新异常");
        }
        //将ai生成后的时间更新到最新
        int timed = conversationRepository.touchUpdatedAt(conversationId, LOCAL_USER_ID);
        if (timed != 1) {
            throw new IllegalStateException("会话时间更新失败");
        }
        if (settingService.isAutoExtractionEnabled()) {
            //取出用户消息
            Message userSource = thisMessages.stream()
                    .filter(item -> "user".equals(item.role()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("聊天完成时未找到对应的用户消息"));
            long unfinished = memoryExtractionTaskRepository.countUnfinished(LOCAL_USER_ID);
            if (unfinished < MAX_UNFINISHED_EXTRACT_TASKS) {
                memoryExtractionTaskRepository.save(new MemoryExtractionTask(
                        null,
                        LOCAL_USER_ID,
                        userSource.id(),
                        "pending",
                        0,
                        5,  //间隔5s
                        null,
                        null,
                        null
                ));
            } else {
                log.warn("Memory extraction skipped: reason=QUEUE_FULL,conversationId={}, sourceMessageId={}, unfinishedTasks={}",
                        conversationId, userSource.id(), unfinished);
            }
        }
        return GenerationCompletionResult.COMPLETED;
    }

    //如果失败，那么保存部分回答
    @Transactional
    public boolean failGeneration(Long conversationId, UUID requestId, String partialContent, String errorCode) {
        if (conversationId == null || requestId == null || partialContent == null ||
                partialContent.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_UTF8_BYTES_LIMITED || errorCode == null ||
                !errorCode.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("保存生成失败的参数不合法");
        }
        Optional<Conversation> owned = conversationRepository.findOwnedByIdForUpdate(conversationId, LOCAL_USER_ID);
        if (owned.isEmpty() || owned.get().deleted()) {
            return false;
        }
        Optional<Message> assistant = messageRepository.findByConversationIdAndRequestId(conversationId, requestId.toString())
                .stream()
                .filter(item -> "assistant".equals(item.role()))
                .findFirst();
        if (assistant.isEmpty()) {
            return false;
        }
        Message stored = assistant.get();
        //如果状态同样是failed，比较是否是同一份内容
        if ("failed".equals(stored.status())) {
            return partialContent.equals(stored.content()) && errorCode.equals(stored.errorCode());
        }
        //如果状态是completed，那么就不允许执行
        if (!"generating".equals(stored.status())) {
            return false;
        }
        int updated = messageRepository.markAssistantMessageFailed(partialContent, errorCode, conversationId, requestId.toString());
        if (updated == 0) {
            return false;
        }
        if (updated != 1) {
            throw new IllegalStateException("生成失败保存的部分内容参数异常");
        }
        int timed = conversationRepository.touchUpdatedAt(conversationId, LOCAL_USER_ID);
        if (timed != 1) {
            throw new IllegalStateException("会话时间更新失败");
        }
        return true;
    }

    @Transactional
    public boolean cancelGeneration(Long conversationId, UUID requestId, String partialContent) {
        if (conversationId == null || conversationId <= 0 || requestId == null
                || partialContent == null || partialContent.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_UTF8_BYTES_LIMITED) {
            throw new IllegalArgumentException("保存取消结果的参数不合法");
        }
        //确认回话+锁住回话
        Optional<Conversation> owned = conversationRepository.findOwnedByIdForUpdate(conversationId, LOCAL_USER_ID);
        if (owned.isEmpty() || owned.get().deleted()) {
            return false;
        }
        //找到ai已经回复的消息
        Optional<Message> assistant = messageRepository.findByConversationIdAndRequestId(conversationId, requestId.toString())
                .stream()
                .filter(item -> "assistant".equals(item.role()))
                .findFirst();
        if (assistant.isEmpty()) {
            return false;
        }
        Message stored = assistant.get();
        if ("cancelled".equals(stored.status())) {
            return partialContent.equals(stored.content()) && stored.errorCode() == null;
        }
        if (!"generating".equals(stored.status())) {
            return false;
        }
        int updated = messageRepository.markAssistantMessageCancelled(conversationId, requestId.toString(), partialContent);
        if (updated == 0) {
            return false;
        }
        if (updated != 1) {
            throw new IllegalStateException("更新已经取消的AI消息时，记录数不正确");
        }
        int timed = conversationRepository.touchUpdatedAt(conversationId, LOCAL_USER_ID);
        if (timed != 1) {
            throw new IllegalStateException("会话更新时间失败");
        }
        return true;
    }

    //查询请求对应的消息情况
    @Transactional(readOnly = true)
    public Optional<List<Message>> findRequestMessages(Long conversationId, UUID requestId) {
        if (conversationId == null || conversationId <= 0 || requestId == null) {
            throw new IllegalArgumentException("查询请求的参数不合法");
        }
        //会话不存在或不属于当前用户
        if (conversationRepository.findByIdAndUserIdAndDeletedFalse(conversationId, LOCAL_USER_ID).isEmpty()) {
            return Optional.empty();
        }
        //会话存在，但是当前还未写入消息
        return Optional.of(messageRepository.findByConversationIdAndRequestId(conversationId, requestId.toString()));
    }

    //启动时处理上一次没有结果的线程
    @Transactional
    public int interruptUnfinishGenerations() {
        return messageRepository.markGeneratingAssistantMessagesInterrupted();
    }

    //读取AI可以使用的历史轮次
    @Transactional(readOnly = true)
    public Optional<List<ConversationTurn>> listConversationTurns(Long conversationId, Long beforeSequence, int limit) {
        if (conversationId == null || conversationId <= 0 || beforeSequence == null || beforeSequence <= 0 || limit < 1 || limit > 50) {
            throw new IllegalArgumentException("读取历史消息轮次的参数不合法");
        }
        //先查会话归属
        if (conversationRepository.findByIdAndUserIdAndDeletedFalse(conversationId, LOCAL_USER_ID).isEmpty()) {
            return Optional.empty();
        }
        List<ConversationTurn> turns = new ArrayList<>(
                messageRepository.findCompletedTurnsBefore(conversationId, beforeSequence, limit)
        );
        //数据库倒序取最近的消息，交给AI前回复到从旧到新的顺序
        Collections.reverse(turns);
        return Optional.of(turns);
    }
}


