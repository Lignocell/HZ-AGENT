package com.hzagent;

import com.hzagent.domain.conversation.Memory;
import com.hzagent.infrastructure.database.conversation.MemoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = "chat.recover-on-startup=false")
@Transactional
class MemoryRepositoryTest {

    private long testUserId;

    @Autowired
    private MemoryRepository memoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void createTestUser() {
        // 临时用户及其记忆随测试事务回滚，不使用本地用户的数据。
        testUserId = ThreadLocalRandom.current()
                .nextLong(1_000_000L, Long.MAX_VALUE);

        jdbcTemplate.update(
                "INSERT INTO `user` (id, name) VALUES (?, ?)",
                testUserId,
                "记忆测试用户"
        );
    }

    @Test
    void savesMemoryAndReadsDatabaseGeneratedFields() {
        Memory memory = saveManual(
                "profile", "profile.name", "张三", "active"
        );

        // 验证数据库生成的字段确实能映射回 Java。
        assertNotNull(memory.id());
        assertNotNull(memory.createdAt());
        assertNotNull(memory.updatedAt());
        assertEquals("profile.name", memory.activeKey());
        assertNull(memory.activeEventFingerprint());

        Memory active = memoryRepository
                .findActiveMemoryByKey(testUserId, "profile.name")
                .orElseThrow();

        assertEquals(memory.id(), active.id());
        assertEquals("张三", active.content());

        // 不能通过另一个用户的身份读取这条记忆。
        assertTrue(memoryRepository
                .findMemoryByIdAndUserId(memory.id(), 2L)
                .isEmpty());
    }

    @Test
    void rejectsSecondActiveValueForSameKey() {
        saveManual("profile", "profile.name", "张三", "active");

        assertThrows(
                DuplicateKeyException.class,
                () -> insertManual(
                        "profile", "profile.name", "李四", "active"
                )
        );
    }

    @Test
    void allowsSeveralHistoricalValuesAndOneActiveValue() {
        Memory first = saveManual(
                "profile", "profile.name", "张三", "active"
        );

        jdbcTemplate.update("""
                UPDATE memory
                SET status = 'superseded', version = version + 1
                WHERE id = ?
                """, first.id());

        Memory second = saveManual(
                "profile", "profile.name", "李四", "active"
        );

        jdbcTemplate.update("""
                UPDATE memory
                SET status = 'superseded', version = version + 1
                WHERE id = ?
                """, second.id());

        Memory current = saveManual(
                "profile", "profile.name", "王五", "active"
        );

        Memory oldFirst = memoryRepository
                .findMemoryByIdAndUserId(first.id(), testUserId)
                .orElseThrow();

        Memory oldSecond = memoryRepository
                .findMemoryByIdAndUserId(second.id(), testUserId)
                .orElseThrow();

        // 状态改变后，数据库自动把旧记录的 active_key 改为 NULL。
        assertEquals("superseded", oldFirst.status());
        assertNull(oldFirst.activeKey());
        assertNull(oldSecond.activeKey());
        assertEquals(Long.valueOf(2L), oldFirst.version());

        assertEquals(
                current.id(),
                memoryRepository
                        .findActiveMemoryByKey(testUserId, "profile.name")
                        .orElseThrow()
                        .id()
        );

        assertEquals(
                3,
                memoryRepository.findMemoryByUserId(testUserId).size()
        );
    }

    @Test
    void rejectsDuplicateActiveEventButAllowsFreshRecordAfterDeletion() {
        String content = "我做过 Go 后端实习";
        Memory event = saveManual("event", null, content, "active");

        assertNull(event.activeKey());
        assertNotNull(event.activeEventFingerprint());
        assertEquals(64, event.activeEventFingerprint().length());

        assertThrows(
                DuplicateKeyException.class,
                () -> insertManual("event", null, content, "active")
        );

        jdbcTemplate.update("""
                UPDATE memory
                SET status = 'deleted', version = version + 1
                WHERE id = ?
                """, event.id());

        Memory old = memoryRepository
                .findMemoryByIdAndUserId(event.id(), testUserId)
                .orElseThrow();

        assertNull(old.activeEventFingerprint());

        // 手工新增另一条记录，不是恢复旧记录。
        Memory fresh = saveManual("event", null, content, "active");

        assertNotEquals(event.id(), fresh.id());
        assertEquals(
                event.activeEventFingerprint(),
                fresh.activeEventFingerprint()
        );
    }

    @Test
    void rejectsSourceMessageWithoutEvidence() {
        DataAccessException exception = assertThrows(
                DataAccessException.class,
                () -> jdbcTemplate.update("""
                        INSERT INTO memory (
                            user_id, type, memory_key, content,
                            source_message_id, status, version
                        )
                        VALUES (?, 'profile', 'profile.name',
                                '张三', 108, 'active', 1)
                        """, testUserId)
        );

        // 检查数据库实际拒绝的原因，不依赖 Spring 对异常的具体分类。
        SQLException sqlException = assertInstanceOf(
                SQLException.class, exception.getMostSpecificCause()
        );
        assertEquals(3819, sqlException.getErrorCode());
        assertTrue(sqlException.getMessage().contains("check_memory_source"));
    }

    private Memory saveManual(
            String type,
            String key,
            String content,
            String status
    ) {
        Memory saved = memoryRepository.save(new Memory(
                null, testUserId, type, key, content,
                null, null, status, 1L,
                null, null, null, null
        ));

        // 重新读取数据库生成的时间和生成列。
        return memoryRepository
                .findMemoryByIdAndUserId(saved.id(), testUserId)
                .orElseThrow();
    }

    private void insertManual(
            String type,
            String key,
            String content,
            String status
    ) {
        jdbcTemplate.update("""
                INSERT INTO memory (
                    user_id, type, memory_key, content, status, version
                )
                VALUES (?, ?, ?, ?, ?, 1)
                """, testUserId, type, key, content, status);
    }
}
