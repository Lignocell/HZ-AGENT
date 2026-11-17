package com.hzagent.domain.user;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Table("user")
public record User(
        @Id Long id,
        String name,
        Boolean memoryAutoExtraction,
        @ReadOnlyProperty LocalDateTime createdAt
) {
}