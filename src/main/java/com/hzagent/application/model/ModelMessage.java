package com.hzagent.application.model;

import java.util.Objects;
import java.util.Set;

public record ModelMessage(String role, String content) {
    private static final Set<String> ALLOWED_ROLES = Set.of("system", "user", "assistant");

    public ModelMessage {
        if (role == null || !ALLOWED_ROLES.contains(role)) {
            throw new IllegalArgumentException("不支持的消息角色" + role);
        }
        Objects.requireNonNull(content, "消息内容不能为空");
    }
}
