package com.hzagent;

import com.hzagent.application.chat.ContextAssembler;
import com.hzagent.application.chat.ContextInputTooLongException;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.domain.conversation.ConversationTurn;
import com.hzagent.domain.conversation.Memory;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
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

    @Test
    void includesMemoryAsReferenceDataBeforeHistoryAndCurrentInput() {
        Memory memory = activeMemory(7L, "profile.name", "称呼标记小舟");
        List<ConversationTurn> history = List.of(
                new ConversationTurn(1L, "上一轮问题", "上一轮回答")
        );

        List<ModelMessage> messages = assembler.assemble(
                history, List.of(memory), "当前问题", 4096, 2048
        );

        assertEquals(
                List.of("system", "user", "user", "assistant", "user"),
                messages.stream().map(ModelMessage::role).toList()
        );
        assertFalse(messages.get(0).content().contains(memory.content()));

        String reference = messages.get(1).content();
        assertTrue(reference.contains("key=profile.name"));
        assertTrue(reference.contains("value=" + memory.content()));
        assertTrue(reference.contains("memoryId=7"));
        assertTrue(reference.contains("source=manual"));

        assertEquals(
                List.of(
                        new ModelMessage("user", "上一轮问题"),
                        new ModelMessage("assistant", "上一轮回答"),
                        new ModelMessage("user", "当前问题")
                ),
                messages.subList(2, messages.size())
        );
        assertWithinInputBudget(messages, 4096, 2048);
    }

    @Test
    void estimatesOnlyInjectedDataInsteadOfTheEntireMemoryRecord() {
        String evidence = "我不喝咖啡。" + "原话补充".repeat(300);
        Memory memory = new Memory(
                8L, 1L, "preference", "preference.beverage", "不喝咖啡",
                108L, evidence, "active", 1L,
                null, null, "preference.beverage", null
        );

        List<ModelMessage> messages = assembler.assemble(
                List.of(), List.of(memory), "我的饮品偏好是什么？", 4096, 2048
        );

        // 原始证据很长，但它不在本次注入文本中，不应挤掉这条短记忆。
        assertEquals(3, messages.size());
        assertTrue(messages.get(1).content().contains("value=不喝咖啡"));
        assertTrue(messages.get(1).content().contains("source=message#108"));
        assertFalse(messages.get(1).content().contains("原话补充"));
        assertWithinInputBudget(messages, 4096, 2048);
    }

    @Test
    void limitsTheCombinedMemoryBlockRatherThanEachRecordSeparately() {
        Memory first = activeMemory(
                1L, "preference.reply_style", "甲".repeat(250)
        );
        Memory second = activeMemory(
                2L, "preference.beverage", "乙".repeat(250)
        );

        List<ModelMessage> messages = assembler.assemble(
                List.of(), List.of(first, second), "当前问题", 4096, 2048
        );

        assertEquals(3, messages.size());
        assertTrue(messages.get(1).content().contains(first.content()));
        assertFalse(messages.get(1).content().contains(second.content()));
        assertEquals(new ModelMessage("user", "当前问题"), messages.get(2));
        assertWithinInputBudget(messages, 4096, 2048);
    }

    @Test
    void reservesMemoryBudgetBeforeSelectingCompleteHistoryTurns() {
        ConversationTurn turn = new ConversationTurn(
                1L, "旧问".repeat(80), "旧答".repeat(80)
        );
        List<ConversationTurn> history = List.of(turn);
        Memory memory = activeMemory(
                1L, "preference.reply_style", "偏好".repeat(100)
        );

        List<ModelMessage> withoutMemory = assembler.assemble(
                history, "当前问题", 4096, 2048
        );
        assertEquals(
                List.of(
                        new ModelMessage("user", turn.userContent()),
                        new ModelMessage("assistant", turn.assistantContent()),
                        new ModelMessage("user", "当前问题")
                ),
                withoutMemory.subList(1, withoutMemory.size())
        );

        List<ModelMessage> withMemory = assembler.assemble(
                history, List.of(memory), "当前问题", 4096, 2048
        );

        // 历史单独能放下，加入记忆后必须整轮裁掉，不能让两者合计超限。
        assertEquals(3, withMemory.size());
        assertTrue(withMemory.get(1).content().contains(memory.content()));
        assertFalse(withMemory.stream().anyMatch(message ->
                message.content().equals(turn.userContent())
                        || message.content().equals(turn.assistantContent())));
        assertEquals(new ModelMessage("user", "当前问题"), withMemory.get(2));
        assertWithinInputBudget(withMemory, 4096, 2048);
    }

    @Test
    void skipsAnOversizedMemoryAndStillIncludesALaterSmallMemory() {
        Memory oversized = activeMemory(
                1L, "preference.reply_style", "长".repeat(300)
        );
        Memory small = activeMemory(2L, "profile.name", "小舟");
        String currentInput = "当前问题".repeat(60);

        List<ModelMessage> messages = assembler.assemble(
                List.of(), List.of(oversized, small), currentInput, 4096, 2048
        );

        assertEquals(3, messages.size());
        String reference = messages.get(1).content();
        assertTrue(reference.contains("key=profile.name"));
        assertTrue(reference.contains("value=小舟"));
        assertFalse(reference.contains("key=preference.reply_style"));
        assertFalse(reference.contains(oversized.content()));
        assertEquals(new ModelMessage("user", currentInput), messages.get(2));
        assertWithinInputBudget(messages, 4096, 2048);
    }

    @Test
    void omitsTheReferenceMessageWhenNoMemoryFits() {
        Memory oversized = activeMemory(
                1L, "preference.reply_style", "长".repeat(300)
        );
        String currentInput = "当前问题".repeat(60);

        List<ModelMessage> messages = assembler.assemble(
                List.of(), List.of(oversized), currentInput, 4096, 2048
        );

        assertEquals(
                List.of("system", "user"),
                messages.stream().map(ModelMessage::role).toList()
        );
        assertEquals(new ModelMessage("user", currentInput), messages.get(1));
        assertWithinInputBudget(messages, 4096, 2048);
    }

    @Test
    void formatsEventMemoryWithoutNullKey() {
        Memory eventMemory = new Memory(
                12L, 1L, "event", null, "下周三要参加后端面试",
                88L, "我下周三要参加后端面试", "active", 1L,
                null, null, null, null
        );

        List<ModelMessage> messages = assembler.assemble(
                List.of(), List.of(eventMemory), "最近面试怎么准备？", 4096, 2048
        );

        assertEquals(3, messages.size());
        String reference = messages.get(1).content();
        assertFalse(reference.contains("key=null"));
        assertTrue(reference.contains("type=event"));
        assertTrue(reference.contains("value=下周三要参加后端面试"));
        assertTrue(reference.contains("memoryId=12"));
        assertTrue(reference.contains("source=message#88"));
        assertWithinInputBudget(messages, 4096, 2048);
    }

    private Memory activeMemory(long id, String key, String content) {
        String type = key.startsWith("profile.") ? "profile" : "preference";
        return new Memory(
                id, 1L, type, key, content,
                null, null, "active", 1L,
                null, null, key, null
        );
    }

    private void assertWithinInputBudget(
            List<ModelMessage> messages,
            int contextWindow,
            int maxOutputTokens
    ) {
        // 按当前估算约定检查最终产物，而不是读取生产代码的中间计数。
        long estimatedInput = 64L + messages.stream()
                .mapToLong(message ->
                        (long) message.content().getBytes(StandardCharsets.UTF_8).length + 16)
                .sum();
        int inputBudget = contextWindow - maxOutputTokens - 256;
        assertTrue(
                estimatedInput <= inputBudget,
                "最终消息估算开销 " + estimatedInput + " 超过输入预算 " + inputBudget
        );
    }
}
