package com.hzagent.api.conversation;


import java.time.Instant;

public record ConversationMessageView(
        Long id,
        Long conversationId,
        Long sequence,
        String role,
        String content,
        String status,
        String model,
        String errorCode,
        Instant createdAt,
        Instant completedAt
) {
}
