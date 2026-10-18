package com.hzagent.application.conversation;

import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.conversation.MessageRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.hzagent.application.conversation.GenerationRegistrationResult.Status;


import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class ConversationService {

    private static final long LOCAL_USER_ID = 1L;

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;

    public ConversationService(ConversationRepository conversationRepository, MessageRepository messageRepository) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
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
            messages = messageRepository.findLatest(conversationId, limit);
        } else {
            //如果存在顺序号
            messages = messageRepository.findBeforeSequence(conversationId, beforeSequence, limit);
        }
        //复制查询结果，由于顺序号查询是倒序查询，但是呈现则需要反转顺序号*
        List<Message> orderedMessages = new ArrayList<>(messages);
        Collections.reverse(orderedMessages);

        return Optional.of(orderedMessages);
    }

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
        String requestKey = requestId.toString();
        List<Message> existing = messageRepository.findByConversationIdAndRequestId(conversationId, requestKey);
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
        int updated = conversationRepository.advancedNextSequenceByTwo(conversationId, LOCAL_USER_ID, userSequence);
        if (updated != 1) {
            throw new IllegalStateException("会话顺序更新失败");
        }
        //如果不存在相同序号冲突，那么直接new
        Message userMessage = messageRepository.save(new Message(
                null,
                conversationId,
                requestKey,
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
                requestKey,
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
}


