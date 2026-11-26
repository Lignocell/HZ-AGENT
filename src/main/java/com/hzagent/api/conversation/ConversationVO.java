package com.hzagent.api.conversation;

import java.time.Instant;

public record ConversationVO(
        Long id,
        String title,
        Instant createdAt,
        Instant updatedAt
) {
}
