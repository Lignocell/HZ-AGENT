package com.hzagent.api.conversation;

import java.time.Instant;

public record ConversationView(
        Long id,
        String title,
        Instant createdAt,
        Instant updatedAt
) {
}
