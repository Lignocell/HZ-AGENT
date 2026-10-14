package com.hzagent.domain.conversation;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;


@Table("conversation")
public record Conversation(
        @Id Long id,
        Long userId,
        String title,
        Long nextSequence,
        @ReadOnlyProperty LocalDateTime createdAt,
        @ReadOnlyProperty LocalDateTime updatedAt,
        boolean deleted

) {
}
