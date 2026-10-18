package com.hzagent.api.conversation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * 通过UUID实现防重机制
 */
public record ConversationChatInput(
        @NotNull(message = "requestId不能为空")
        UUID requestId,
        @NotBlank(message = "消息不能为空")
        @Size(max = 2000, message = "消息不能超过2000字符")
        String message
) {
}
