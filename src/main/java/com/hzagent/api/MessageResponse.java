package com.hzagent.api;


import java.time.Instant;

public record MessageResponse(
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
