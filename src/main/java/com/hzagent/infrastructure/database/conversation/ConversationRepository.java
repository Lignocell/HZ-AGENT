package com.hzagent.infrastructure.database.conversation;

import com.hzagent.domain.conversation.Conversation;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

//读写Conversation表的工具
public interface ConversationRepository extends CrudRepository<Conversation, Long> {
    //列表查询
    List<Conversation> findByUserIdAndDeletedFalse(Long userId, Pageable page);


    //删除会话用到的方法
    //查询当前用户会话
    @Query("select * from conversation where id = :id and user_id = :userId for update ")
    //悲观锁
    Optional<Conversation> findOwnedByIdForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    //查询当前会话中有多少消息正在生成
    @Query("select count(*) from message where conversation_id=:conversationId and status ='generating'")
    long countGeneratingMessages(@Param("conversationId") Long conversationId);

    //删除当前会话中的消息
    @Modifying
    @Query("delete from message where conversation_id=:conversationId")
    void deleteMessages(@Param("conversationId") Long conversationId);

    //删除当前用户的会话
    @Modifying
    @Query("delete from conversation where id=:id and user_id=:userId")
    int deleteOwnedById(@Param("id") Long id, @Param("userId") Long userId);

    //查询属于当前用户、未删除的会话（给Message做用户权限校验）
    Optional<Conversation> findByIdAndUserIdAndDeletedFalse(Long id, Long userId);
}
