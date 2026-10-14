package com.hzagent.application.conversation;

import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.ConversationMessage;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import com.hzagent.infrastructure.database.conversation.ConversationMessageRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Service
public class ConversationService {

    private static final long LOCAL_USER_ID = 1L;

    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository messageRepository;

    public ConversationService(ConversationRepository conversationRepository, ConversationMessageRepository messageRepository) {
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
    public Optional<List<ConversationMessage>> listMessages(Long conversationId, Long beforeSequence, int limit) {
        //鉴权
        if (conversationRepository.findByIdAndUserIdAndDeletedFalse(conversationId, LOCAL_USER_ID).isEmpty()) {
            return Optional.empty();
        }
        //读取消息顺序号
        List<ConversationMessage> messages;
        if (beforeSequence == null) {
            //首先先读取最近消息
            messages = messageRepository.findLatest(conversationId, limit);
        }else{
            //如果存在顺序号
            messages=messageRepository.findBeforeSequence(conversationId, beforeSequence, limit);
        }
        //复制查询结果，由于顺序号查询是倒序查询，但是呈现则需要反转顺序号*
        List<ConversationMessage>orderedMessages=new ArrayList<>(messages);
        Collections.reverse(orderedMessages);

        return Optional.of(orderedMessages);
    }
}
