package com.hzagent.api.memory;

import com.hzagent.domain.conversation.Memory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

public record MemoryView(Long id, String type, String memoryKey,
                         String memoryValue, String content, String origin,
                         String status, Long version, Long sourceMessageId,
                         String evidence, Instant createdAt, Instant updatedAt) {
    //将字段名展示成中文
    private static final Map<String, String> FIELD_LABELS = Map.of(
            "profile.name", "如何称呼你",
            "profile.occupation", "职业 / 身份",
            "preference.reply_style", "回答风格",
            "preference.beverage", "饮品偏好"
    );

    public static MemoryView from(Memory memory) {
        //区分是事件还是画像/偏好
        boolean event = "event".equals(memory.type());
        //作为固定画像或偏好的值
        String memoryValue = event ? null : memory.content();
        String displayContent = event ? memory.content() : FIELD_LABELS.get(memory.memoryKey()) + ":" + memory.content();
        String origin = memory.sourceMessageId() == null ? "manual" : "extracted";
        return new MemoryView(
                memory.id(),
                memory.type(),
                memory.memoryKey(),
                memoryValue,
                displayContent,
                origin,
                memory.status(),
                memory.version(),
                memory.sourceMessageId(),
                memory.evidence(),
                memory.createdAt().toInstant(ZoneOffset.UTC),
                memory.updatedAt().toInstant(ZoneOffset.UTC)
        );
    }
}
