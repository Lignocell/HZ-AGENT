package com.hzagent.application.conversation;

import com.hzagent.domain.conversation.Message;

/**
 * 请求调用后对请求进行UUID校验产生的结果
 */
public record GenerationRegistrationResult(Status status, Message userMessage, Message assistantMessage) {

    public enum Status {
        REGISTERED,  //成功登记
        NOT_FOUND,  //会话不存在
        REQUEST_IN_PROGRESS,  //相同请求正在生成
        REQUEST_FINISHED,  //相同请求生成已经结束
        REQUEST_CONTENT_CONFLICT,  //相同请求编号，但文字不同
        CONVERSATION_BUSY  //该会话正在生成其他请求

    }
}

