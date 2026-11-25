package com.hzagent.infrastructure.database.conversation;

import com.hzagent.domain.conversation.Memory;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MemoryRepository extends CrudRepository<Memory, Long> {
    //根据用户ID查询用户的记忆
    List<Memory> findMemoryByUserId(Long userId);

    //根据记忆ID查询记忆
    Optional<Memory> findMemoryByIdAndUserId(Long id, Long userId);

    //根据固定key查询当前有效的画像和偏好
    @Query("select * from memory where user_id=:userId and active_key=:memoryKey")
    Optional<Memory> findActiveMemoryByKey(
            @Param("userId") Long userId,
            @Param("memoryKey") String memoryKey
    );

    @Modifying
    @Query("update memory set status='deleted',version=version+1 where id=:id and user_id=:userId and status<>'deleted'")
    void deleteMemoriesById(@Param("id") Long id, @Param("userId") Long userId);

    @Query("select * from memory where user_id=:userId and active_key in (:memoryKeys) order by memory_key")
    List<Memory> findActiveByKeys(@Param("userId") Long userId, @Param("memoryKeys") Collection<String> memoryKeys);

    //查询当前消息以前有没有生成保存过记忆
    @Query("select * from memory where user_id=:userId and source_message_id=:sourceMessageId order by id for update ")
    List<Memory> findBySource(@Param("userId") Long userId, @Param("sourceMessageId") Long sourceMessageId);

    //删除会话前，清除所有属于该会话的记忆
    @Modifying
    @Query("update memory m join message s on s.id=m.source_message_id" +
            " set m.status='deleted',m.version=m.version+1 where m.user_id=:userId and s.conversation_id=:conversationId and m.status<>'deleted'")
    void deleteMemoryBySourceConversation(@Param("conversationId") Long conversationId, @Param("userId") Long userId);

    //查询相同Key相同用户的记忆
    @Query("select * from memory where user_id=:userId and active_key=:memoryKey for update")
    Optional<Memory> findActiveMemoryByKeyForUpdate(@Param("userId") Long userId, @Param("memoryKey") String memoryKey);

    //查询相同文本相同用户的记忆
    @Query("select * from memory where user_id=:userId and active_event_fingerprint=SHA2(:content,256) for update")
    Optional<Memory> findActiveEventByContentForUpdate(@Param("userId") Long userId, @Param("content") String content);

    //将某条记忆状态改为“被取代”
    @Modifying
    @Query("update memory set status='superseded' ,version=version+1 where id=:id and user_id=:userId and status='active'")
    int markSuperseded(@Param("id") Long id, @Param("userId") Long userId);

    //根据id列表批量查询记忆
    @Query("select * from memory where user_id=:userId and status='active' and id in (:ids)")
    List<Memory> findActiveByIds(@Param("ids") Collection<Long> ids, @Param("userId") Long userId);

    //查询用户的所有有效记忆
    @Query("select * from memory where user_id=:userId and status='active' order by id")
    List<Memory> findActiveByUserId(@Param("userId") Long userId);
}
