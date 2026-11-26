package com.hzagent.infrastructure.database.conversation;


import com.hzagent.domain.conversation.ConversationTurn;
import com.hzagent.domain.conversation.Message;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MessageRepository extends CrudRepository<Message, Long> {
    //第一次打开会话，读取最近的消息
    //limit作为每次读取数量的限制
    @Query("select * from message where conversation_id = :conversationId order by `sequence` desc limit :limit")
    List<Message> findLatestByConversationId(
            @Param("conversationId") Long conversationId,
            @Param("limit") int limit
    );

    //加载更早的消息记录，读取指定顺序号之前的消息
    @Query("select * from message where conversation_id = :conversationId and `sequence` < :beforeSequence order by `sequence` desc limit :limit")
    List<Message> findByConversationIdBeforeSequence(
            @Param("conversationId") Long conversationId,
            @Param("beforeSequence") Long beforeSequence,
            @Param("limit") int limit
    );

    //查询同UUID的消息（重复调用机制）
    @Query("select * from message where conversation_id=:conversationId and request_id=:requestId order by sequence desc")
    List<Message> findByConversationIdAndRequestId(
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId
    );

    //AI生成完成后更新数据库
    @Modifying
    @Query("update message set content=:content,status='completed',model=:model,error_code=null,completed_at=utc_timestamp(6)" +
            " where conversation_id=:conversationId and request_id=:requestId and role='assistant' and status='generating'")
    int markAssistantMessageCompleted(
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId,
            @Param("content") String content,
            @Param("model") String model
    );

    //生成失败数据库涉及更新
    @Modifying
    @Query("update message set content=:content ,status='failed',error_code=:errorCode,completed_at=utc_timestamp(6)" +
            "where conversation_id=:conversationId and request_id=:requestId and role='assistant' and status='generating'")
    int markAssistantMessageFailed(
            @Param("content") String content,
            @Param("errorCode") String errorCode,
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId
    );

    //用户点击取消后数据库更新
    @Modifying
    @Query("update message set content=:content,status='cancelled',error_code=null,completed_at=utc_timestamp(6)" +
            "where conversation_id=:conversationId and request_id=:requestId and role='assistant' and status='generating'")
    int markAssistantMessageCancelled(
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId,
            @Param("content") String content
    );

    //服务重启后，旧线程都不存在，把状态改为中断
    @Modifying
    @Query("update message set status ='interrupted',error_code='APPLICATION_RESTARTED' ,completed_at=utc_timestamp(6)" +
            "where role='assistant' and status='generating'")
    int markGeneratingAssistantMessagesInterrupted();

    /**
     * 读取指定顺序号之前，最近若干轮成功完成的对话。
     *
     * @param conversationId 会话编号
     * @param beforeSequence 当前会话中最新的消息序号
     * @param limit          倒序取最近的limit轮消息
     * @return 一轮完整对话
     */
    @Query("select u.sequence as user_sequence , u.content AS user_content,a.content as assistant_content " +
            "from message u join message a on" +
            " a.conversation_id =u.conversation_id and a.request_id=u.request_id and a.role='assistant' and a.status='completed'" +
            " where u.conversation_id=:conversationId and u.role = 'user' and u.status='completed' and u.sequence<:beforeSequence" +
            " and a.sequence<:beforeSequence order by u.sequence desc limit :limit")
    List<ConversationTurn> findCompletedTurnsBefore(@Param("conversationId") Long conversationId,
                                                    @Param("beforeSequence") Long beforeSequence,
                                                    @Param("limit") int limit
    );

    //根据消息id查询用户会话， 确认属于当前用户且消息回复完成
    @Query("select u.* from message u " +
            "join conversation c on c.id=u.conversation_id join message a on a.conversation_id=u.conversation_id and a.request_id=u.request_id" +
            " where u.id=:messageId and c.user_id=:userId and c.deleted=false " +
            "and u.role='user' and u.status='completed' and a.role='assistant' and a.status='completed'")
    Optional<Message> findCompletedUserMessageForMemory(@Param("messageId") Long messageId, @Param("userId") Long userId);

}
