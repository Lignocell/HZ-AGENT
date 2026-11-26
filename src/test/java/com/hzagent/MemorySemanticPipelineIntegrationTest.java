package com.hzagent;

import com.hzagent.application.memory.vector.MemoryIndexWorker;
import com.hzagent.application.memory.vector.MemoryRecallService;
import com.hzagent.application.memory.MemoryService;
import com.hzagent.application.memory.vector.MemoryVectorStore;
import com.hzagent.domain.memory.Memory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = {
        "chat.recover-on-startup=false",
        "qdrant.collection-name=hz_memories_test"
})
class MemorySemanticPipelineIntegrationTest {

    @Autowired
    private MemoryService memoryService;

    @Autowired
    private MemoryIndexWorker memoryIndexWorker;

    @Autowired
    private MemoryRecallService memoryRecallService;

    @Autowired
    private MemoryVectorStore vectorStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void indexesRecallsBlocksDeletedAndRebuildsFromMysql() {
        String marker = UUID.randomUUID().toString().substring(0, 8);
        Memory created = memoryService.createMemory(
                "event",
                null,
                "下周四要去杭州参加后端研发复试 [" + marker + "]"
        );

        try {
            // 触发索引同步（或等待后台任务完成）
            drainIndexTasks(created.id());

            // 1. 同义中文提问命中语义召回
            List<Memory> relevant = memoryRecallService.recallMemory("杭州后台开发二面需要注意什么");
            assertTrue(
                    relevant.stream().anyMatch(m -> created.id().equals(m.id())),
                    "语义相关的中文提问应召回该事件记忆"
            );

            // 2. 无关提问被相似度阈值过滤
            List<Memory> unrelated = memoryRecallService.recallMemory("今天晚饭吃炒面还是米饭");
            assertTrue(
                    unrelated.stream().noneMatch(m -> created.id().equals(m.id())),
                    "无关提问不应注入该事件记忆"
            );

            // 3. 模拟清空 Qdrant 中的该条向量后，通过 MySQL 全量重建恢复
            vectorStore.deleteMemory(created.id());
            List<Memory> afterManualVectorDelete = memoryRecallService.recallMemory("杭州后台开发二面需要注意什么");
            assertTrue(afterManualVectorDelete.stream().noneMatch(m -> created.id().equals(m.id())));

            int rebuiltCount = memoryIndexWorker.rebuildAllMemoryVectors();
            assertTrue(rebuiltCount >= 1);

            List<Memory> afterRebuild = memoryRecallService.recallMemory("杭州后台开发二面需要注意什么");
            assertTrue(
                    afterRebuild.stream().anyMatch(m -> created.id().equals(m.id())),
                    "全量重建后应重新召回有效记忆"
            );

            // 4. 在 MySQL 中软删除记忆后，即使 Qdrant 删除任务尚未执行，MySQL 回查也必须立刻拦截
            assertTrue(memoryService.deleteMemory(created.id()));
            List<Memory> immediatelyAfterDelete = memoryRecallService.recallMemory("杭州后台开发二面需要注意什么");
            assertTrue(
                    immediatelyAfterDelete.stream().noneMatch(m -> created.id().equals(m.id())),
                    "删除后的记忆必须立刻被 MySQL 回查拦截，不得注入聊天"
            );

            // 5. 消费删除索引任务，确认任务正常收口
            drainIndexTasks(created.id());
            String latestStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM memory_index_task WHERE memory_id = ? ORDER BY memory_version DESC LIMIT 1",
                    String.class,
                    created.id()
            );
            assertEquals("succeeded", latestStatus);
        } finally {
            vectorStore.deleteMemory(created.id());
            jdbcTemplate.update("DELETE FROM memory_index_task WHERE memory_id = ?", created.id());
            jdbcTemplate.update("DELETE FROM memory WHERE id = ?", created.id());
        }
    }

    private void drainIndexTasks(Long memoryId) {
        for (int i = 0; i < 10; i++) {
            memoryIndexWorker.runNext();
            Integer unfinished = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM memory_index_task WHERE memory_id = ? AND status IN ('pending', 'running')",
                    Integer.class,
                    memoryId
            );
            if (unfinished != null && unfinished == 0) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }
}
