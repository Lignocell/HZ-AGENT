package com.hzagent.application.memory;

import java.util.Map;
import java.util.Set;

public class MemoryRules {
    private static final Map<String, String> KEY_TYPES = Map.of(
            "profile.name", "profile",
            "profile.occupation", "profile",
            "preference.reply_style", "preference",
            "preference.beverage", "preference"
    );
    private static final int MAX_VALUE_LENGTH = 300;
    private static final int MAX_EVENT_LENGTH = 500;

    private MemoryRules() {
    }

    public static Set<String> supportedKeys() {
        return KEY_TYPES.keySet();
    }

    public static String validateAndNormalize(String type, String memoryKey, String content) {
        int maxLength;
        //先判断是否是是事件
        if ("event".equals(type)) {
            if (memoryKey != null) {
                throw new IllegalArgumentException("事件记忆不能指定memoryKey");
            }
            maxLength = MAX_EVENT_LENGTH;
            //再判断其他的
        } else if ("profile".equals(type) || "preference".equals(type)) {
            if (memoryKey == null || !type.equals(KEY_TYPES.get(memoryKey))) {
                throw new IllegalArgumentException("记忆字段不支持或与类型不匹配：type=" + type + ", memoryKey=" + memoryKey);
            }
            maxLength = MAX_VALUE_LENGTH;
        } else {
            throw new IllegalArgumentException("不支持的记忆类型");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        //统一换行格式化
        String normalizedContent = content.replace("\r\n", "\n").replace("\r", "\n").strip();
        if (normalizedContent.length() > maxLength) {
            throw new IllegalArgumentException("记忆内容不能超过" + maxLength + "个字符");
        }
        return normalizedContent;
    }
}
