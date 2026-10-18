package com.hzagent.infrastructure.database.conversation;


import com.hzagent.domain.conversation.Message;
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
}
