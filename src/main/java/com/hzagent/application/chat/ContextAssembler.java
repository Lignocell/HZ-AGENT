package com.hzagent.application.chat;

import com.hzagent.application.model.ModelMessage;
import com.hzagent.domain.conversation.ConversationTurn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 将从数据库中取出的历史内容整理成发给AI的消息列表
 */
@Component
public class ContextAssembler {

    private static final Logger log = LoggerFactory.getLogger(ContextAssembler.class);

    private static final String SYSTEM_PROMPT = "你是 HZ-AGENT，一个私人 AI 助手。优先使用自然、准确的中文回答。不确定的内容直接说明，不要编造。";
    //额外流出的安全阈值
    private static final int SAFETY_MARGIN_TOKENS = 256;
    //每条消息流出的结构开销（不包含正文）
    private static final int MESSAGE_OVERHEAD_TOKENS = 16;
    //整个模型请求额外流出一个其他额外的开销
    private static final int TEMPLATE_OVERHEAD_TOKENS = 64;

    public List<ModelMessage> assemble(List<ConversationTurn> history, String currentInput, int contextWindow, int maxOutputTokens) {

        if (maxOutputTokens <= 0 || contextWindow <= maxOutputTokens) {
            throw new IllegalArgumentException("上下文窗口或输出上限不合法");
        }
        int inputBudget = contextWindow - maxOutputTokens - SAFETY_MARGIN_TOKENS;
        if (inputBudget <= 0) {
            throw new IllegalArgumentException("没有可用的输入预算");
        }
        //先计算当前开销
        long estimatedTokens = TEMPLATE_OVERHEAD_TOKENS + estimateMessageTokens(SYSTEM_PROMPT) + estimateMessageTokens(currentInput);
        if (estimatedTokens > inputBudget) {
            throw new ContextInputTooLongException();
        }

        int firstRetainedIndex = history.size();
        //从最近的一轮历史开始尝试向前循环，计算出上限
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            long turnTokens = estimateMessageTokens(turn.userContent()) + estimateMessageTokens(turn.assistantContent());
            if (estimatedTokens + turnTokens > inputBudget) {
                break;
            }
            estimatedTokens += turnTokens;
            firstRetainedIndex = i;
        }

        //确定最大上限后开始组装
        List<ModelMessage> messages = new ArrayList<>();
        //固定系统设定
        messages.add(new ModelMessage("system", SYSTEM_PROMPT));
        //历史消息转换
        for (int i = firstRetainedIndex; i < history.size(); i++) {
            ConversationTurn turn = history.get(i);
            messages.add(new ModelMessage("user", turn.userContent()));
            messages.add(new ModelMessage("assistant", turn.assistantContent()));
        }
        messages.add(new ModelMessage("user", currentInput));
        log.info("Context assembled: inputBudget={}, estimatedInputTokens={}, retainedTurns={}, droppedTurns={}",
                inputBudget, estimatedTokens, history.size() - firstRetainedIndex, firstRetainedIndex);
        return messages;
    }

    private long estimateMessageTokens(String content) {
        return (long) content.getBytes(StandardCharsets.UTF_8).length + MESSAGE_OVERHEAD_TOKENS;
    }
}
