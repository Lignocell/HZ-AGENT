package com.hzagent.infrastructure.database.memory;

import com.hzagent.domain.memory.MemoryExtractionTask;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface MemoryExtractionTaskRepository extends CrudRepository<MemoryExtractionTask, Long> {


    //删除会话时要保证该会话的任务取消
    @Modifying
    @Query("update memory_extraction_task t join message m on m.id=t.source_message_id " +
            "set t.status='cancelled',t.error_code=NULL where t.user_id =:userId and m.conversation_id=:conversationId and t.status in('pending','running')")
    void cancelBySourceConversationId(@Param("conversationId") Long conversationId, @Param("userId") Long userId);

    //查询一条等待时间已到的任务
    @Query("select * from memory_extraction_task where user_id=:userId and status ='pending' and " +
            "TIMESTAMPADD(SECOND,interval_time,updated_at)<= UTC_TIMESTAMP(6) order by updated_at ,id LIMIT 1")
    Optional<MemoryExtractionTask> findNextReady(@Param("userId") Long userId);

    //只有状态为pending的任务，才允许被提取
    @Modifying
    @Query("update memory_extraction_task set status='running',error_code=NULL where id=:id and user_id=:userId and status='pending'")
    int markRunning(@Param("id") Long id, @Param("userId") Long userId);

    //执行成功
    @Modifying
    @Query("update memory_extraction_task set status='succeeded',error_code=NULL where id=:id and user_id=:userId and status='running'")
    void markSucceeded(@Param("id") Long id, @Param("userId") Long userId);

    //执行失败，进入等待时间
    @Modifying
    @Query("update memory_extraction_task set status='pending' ,retry_count=:retryCount,interval_time=:intervalTime,error_code=:errorCode " +
            "where id=:id and user_id=:userId and status='running'")
    void scheduleRetry(@Param("id") Long id, @Param("userId") Long userId, @Param("retryCount") int retryCount,
                       @Param("intervalTime") int intervalTime, @Param("errorCode") String errorCode);

    // 不再重试，保留失败状态和错误码。
    @Modifying
    @Query(" update memory_extraction_task set status = 'failed', error_code = :errorCode " +
            "where id = :id and user_id = :userId and status = 'running'")
    void markFailed(@Param("id") Long id, @Param("userId") Long userId, @Param("errorCode") String errorCode);

    //运行时系统重启后，状态重置
    @Modifying
    @Query("update memory_extraction_task set status ='pending',error_code='APPLICATION_RESTARTED'where user_id=:userId and status='running'")
    int resetRunningTasksToPending(@Param("userId") Long userId);

    //统计在队列中还占据的任务
    @Query("select count(*) from memory_extraction_task where user_id=:userId and status in('pending','running')")
    long countUnfinished(@Param("userId") Long userId);
}
