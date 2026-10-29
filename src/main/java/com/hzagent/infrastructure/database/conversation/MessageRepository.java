package com.hzagent.infrastructure.database.conversation;


import com.hzagent.domain.conversation.Message;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface MessageRepository extends CrudRepository<Message, Long> {
    //第一次打开会话，读取最近的消息
    //limit作为每次读取数量的限制
    @Query("select * from message where conversation_id = :conversationId order by `sequence` desc limit :limit")
    List<Message> findLatest(
            @Param("conversationId") Long conversationId,
            @Param("limit") int limit
    );

    //加载更早的消息记录，读取指定顺序号之前的消息
    @Query("select * from message where conversation_id = :conversationId and `sequence` < :beforeSequence order by `sequence` desc limit :limit")
    List<Message> findBeforeSequence(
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
    int completeAssistantMessage(
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId,
            @Param("content") String content,
            @Param("model") String model
    );

    //生成失败数据库涉及更新
    @Modifying
    @Query("update message set content=:content ,status='failed',error_code=:errorCode,completed_at=utc_timestamp(6)" +
            "where conversation_id=:conversationId and request_id=:requestId and role='assistant' and status='generating'")
    int failedAssistantMessage(
            @Param("content") String content,
            @Param("errorCode") String errorCode,
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId
    );

    //用户点击取消后数据库更新
    @Modifying
    @Query("update message set content=:content,status='cancelled',error_code=null,completed_at=utc_timestamp(6)" +
            "where conversation_id=:conversationId and request_id=:requestId and role='assistant' and status='generating'")
    int cancelAssistantMessage(
            @Param("conversationId") Long conversationId,
            @Param("requestId") String requestId,
            @Param("content") String content
    );

    //服务重启后，旧线程都不存在，把状态改为中断
    @Modifying
    @Query("update message set status ='interrupted',error_code='APPLICATION_RESTARTED' ,completed_at=utc_timestamp(6)" +
            "where role='assistant' and status='generating'")
    int interruptedAssistantMessage();
}
