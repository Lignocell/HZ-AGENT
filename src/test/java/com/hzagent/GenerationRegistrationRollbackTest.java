package com.hzagent;

import com.hzagent.application.conversation.ConversationService;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.Message;
import com.hzagent.infrastructure.database.conversation.ConversationRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.relational.core.mapping.event.BeforeConvertCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = "chat.recover-on-startup=false")
@Import(GenerationRegistrationRollbackTest.FailureConfig.class)
class GenerationRegistrationRollbackTest {

    private static final UUID FAILING_REQUEST_ID = UUID.randomUUID();

    private static final AtomicInteger USER_ROWS_BEFORE_FAILURE =
            new AtomicInteger(-1);

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void rollsBackSequenceAndUserMessageWhenAssistantSaveFails() {
        USER_ROWS_BEFORE_FAILURE.set(-1);

        Conversation conversation = conversationService.createConversation(
                "generation-rollback-test"
        );

        try {
            assertThrows(
                    RuntimeException.class,
                    () -> conversationService.registerGeneration(
                            conversation.id(),
                            FAILING_REQUEST_ID,
                            "验证生成登记回滚"
                    )
            );

            // 证明异常发生前，用户消息确实已经写入数据库。
            assertEquals(1, USER_ROWS_BEFORE_FAILURE.get());

            // 方法抛出异常后，再独立查询，用户消息也应被回滚。
            Integer remainingMessages = jdbcTemplate.queryForObject(
                    "select count(*) from message where conversation_id = ?",
                    Integer.class,
                    conversation.id()
            );

            assertEquals(Integer.valueOf(0), remainingMessages);

            Conversation stored = conversationRepository
                    .findById(conversation.id())
                    .orElseThrow();

            // 顺序号应恢复到登记前的 1，而不是停留在 3。
            assertEquals(Long.valueOf(1), stored.nextSequence());
        } finally {
            // 仅清理本测试创建的会话，即使断言失败也执行。
            jdbcTemplate.update(
                    "delete from message where conversation_id = ?",
                    conversation.id()
            );
            jdbcTemplate.update(
                    "delete from conversation where id = ?",
                    conversation.id()
            );
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailureConfig {

        @Bean
        BeforeConvertCallback<Message> failAssistantSave(
                JdbcTemplate jdbcTemplate
        ) {
            return new BeforeConvertCallback<Message>() {
                @Override
                public Message onBeforeConvert(Message message) {
                    boolean isTargetRequest = FAILING_REQUEST_ID
                            .toString()
                            .equals(message.requestId());

                    if (isTargetRequest
                            && "assistant".equals(message.role())) {
                        Integer userRows = jdbcTemplate.queryForObject(
                                """
                                select count(*)
                                from message
                                where conversation_id = ?
                                  and request_id = ?
                                  and role = 'user'
                                """,
                                Integer.class,
                                message.conversationId(),
                                message.requestId()
                        );

                        USER_ROWS_BEFORE_FAILURE.set(userRows);

                        throw new IllegalStateException(
                                "测试注入：模拟助手消息保存失败"
                        );
                    }

                    return message;
                }
            };
        }
    }
}