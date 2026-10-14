package com.hzagent.domain.conversation;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Table("message")
public record ConversationMessage(
        @Id Long id,
        Long conversationId,
        String requestId,
        Long sequence,
        String role,
        String content,
        String status,
        String model,
        String errorCode,
        @ReadOnlyProperty LocalDateTime createdAt,
        LocalDateTime completedAt
) {
}
