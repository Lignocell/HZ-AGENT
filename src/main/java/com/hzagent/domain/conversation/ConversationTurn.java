package com.hzagent.domain.conversation;

/**
 * 一轮完成的历史对话（ai+用户）
 *
 * @param userSequence 一轮用户信息的顺序号
 * @param userContent  问题
 * @param assistantContent    AI回答
 */
public record ConversationTurn(Long userSequence, String userContent, String assistantContent) {
}
