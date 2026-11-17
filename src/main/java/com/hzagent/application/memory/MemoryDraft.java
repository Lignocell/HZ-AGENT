package com.hzagent.application.memory;

/**
 *
 * @param content        整理后的内容
 * @param evidence       用户原话
 * @param explicitUpdate AI是否能识别到明确的更新数据库的意图
 */
public record MemoryDraft(
        String type,
        String memoryKey,
        String content,
        String evidence,
        Boolean explicitUpdate
) {
}
