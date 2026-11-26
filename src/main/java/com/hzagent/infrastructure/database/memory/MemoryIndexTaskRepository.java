package com.hzagent.infrastructure.database.memory;

import com.hzagent.domain.memory.MemoryIndexTask;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface MemoryIndexTaskRepository extends CrudRepository<MemoryIndexTask, Long> {

    //幂等登记索引同步任务
    @Modifying
    @Query("insert ignore into memory_index_task (user_id,memory_id,memory_version,status,retry_count,interval_time) " +
            "values (:userId,:memoryId,:memoryVersion,'pending',0,0)")
    void enqueue(@Param("userId") Long userId, @Param("memoryId") Long memoryId, @Param("memoryVersion") Long memoryVersion);

    //删除会话时，同步删除登记同步任务
    @Modifying
    @Query("insert ignore into memory_index_task (user_id,memory_id,memory_version,status,retry_count,interval_time) " +
            "select m.user_id,m.id,m.version,'pending',0,0 " +
            "from memory m join message s on s.id=m.source_message_id where m.user_id=:userId and s.conversation_id=:conversationId and m.status='deleted'")
    void enqueueForDeletedConversation(@Param("conversationId") Long conversationId, @Param("userId") Long userId);

    //查询一条等待时间已到的任务
    @Query("select * from memory_index_task where user_id = :userId and status = 'pending' and " +
            "TIMESTAMPADD(SECOND, interval_time, updated_at) <= UTC_TIMESTAMP(6) order by updated_at, id limit 1")
    Optional<MemoryIndexTask> findNextReady(@Param("userId") Long userId);

    //只有状态为pending的任务，才允许被领取执行
    @Modifying
    @Query("update memory_index_task set status = 'running', error_code = null where id = :id and user_id = :userId and status = 'pending'")
    int markRunning(@Param("id") Long id, @Param("userId") Long userId);

    //执行成功
    @Modifying
    @Query("update memory_index_task set status = 'succeeded', error_code = null where id = :id and user_id = :userId and status = 'running'")
    void markSucceeded(@Param("id") Long id, @Param("userId") Long userId);

    //执行失败，进入等待重试时间
    @Modifying
    @Query("update memory_index_task set status = 'pending', retry_count = :retryCount, interval_time = :intervalTime, error_code = :errorCode " +
            "where id = :id and user_id = :userId and status = 'running'")
    void scheduleRetry(@Param("id") Long id, @Param("userId") Long userId,
                       @Param("retryCount") int retryCount, @Param("intervalTime") int intervalTime,
                       @Param("errorCode") String errorCode);

    //不再重试，保留失败状态和错误码
    @Modifying
    @Query("update memory_index_task set status = 'failed', error_code = :errorCode where id = :id and user_id = :userId and status = 'running'")
    void markFailed(@Param("id") Long id, @Param("userId") Long userId, @Param("errorCode") String errorCode);

    //系统重启后，将遗留的running任务重置回pending
    @Modifying
    @Query("update memory_index_task set status = 'pending', error_code = 'APPLICATION_RESTARTED' where user_id = :userId and status = 'running'")
    int resetRunningTasksToPending(@Param("userId") Long userId);
}
