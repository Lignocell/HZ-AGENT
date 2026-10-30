package com.hzagent;

import com.hzagent.application.chat.ContextAssembler;
import com.hzagent.application.chat.ContextInputTooLongException;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.domain.conversation.ConversationTurn;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContextAssemblerTest {

    private final ContextAssembler assembler = new ContextAssembler();

    @Test
    void assemblesWithoutHistory() {
        List<ModelMessage> messages =
                assembler.assemble(List.of(), "你好", 4096, 2048);

        assertEquals(
                List.of("system", "user"),
                messages.stream().map(ModelMessage::role).toList()
        );
        assertFalse(messages.get(0).content().isBlank());
        assertEquals(new ModelMessage("user", "你好"), messages.get(1));
    }

    @Test
    void dropsOldHistoryAndPreservesRecentCompleteTurns() {
        List<ConversationTurn> history = List.of(
                new ConversationTurn(
                        1L, "旧问题".repeat(1000), "旧回答"
                ),
                new ConversationTurn(
                        3L, "近期问题1", "近期回答1"
                ),
                new ConversationTurn(
                        5L, "近期问题2", "近期回答2"
                )
        );

        List<ModelMessage> messages =
                assembler.assemble(history, "当前问题", 4096, 2048);

        // 除第一条系统消息外，应只包含最近两轮和当前问题。
        assertEquals(
                List.of(
                        new ModelMessage("user", "近期问题1"),
                        new ModelMessage("assistant", "近期回答1"),
                        new ModelMessage("user", "近期问题2"),
                        new ModelMessage("assistant", "近期回答2"),
                        new ModelMessage("user", "当前问题")
                ),
                messages.subList(1, messages.size())
        );
    }

    @Test
    void doesNotSkipAnOversizedRecentTurnToIncludeOlderHistory() {
        List<ConversationTurn> history = List.of(
                new ConversationTurn(1L, "旧问题", "旧回答"),
                new ConversationTurn(
                        3L, "最近问题".repeat(1000), "最近回答"
                )
        );

        List<ModelMessage> messages =
                assembler.assemble(history, "当前问题", 4096, 2048);

        // 最近一轮放不下，就不再加入更旧的历史。
        assertEquals(
                List.of("system", "user"),
                messages.stream().map(ModelMessage::role).toList()
        );
        assertEquals(
                new ModelMessage("user", "当前问题"),
                messages.get(1)
        );
    }

    @Test
    void rejectsOversizedCurrentInput() {
        assertThrows(
                ContextInputTooLongException.class,
                () -> assembler.assemble(
                        List.of(), "长".repeat(2000), 4096, 2048
                )
        );
    }
}