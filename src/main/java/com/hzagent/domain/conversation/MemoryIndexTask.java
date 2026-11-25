package com.hzagent.domain.conversation;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Table("memory_index_task")
public record MemoryIndexTask(
        @Id Long id,
        Long userId,
        Long memoryId,
        Long memoryVersion,
        String status,
        Integer retryCount,
        Integer intervalTime,
        String errorCode,
        @ReadOnlyProperty LocalDateTime createdAt,
        @ReadOnlyProperty LocalDateTime updatedAt
) {
}
