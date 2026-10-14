package com.hzagent.application.model;

import java.util.List;

public record ModelGenerationInput(
        List<ModelMessage> messages,
        int contentWindows,  //模型上下文容量
        int maxOutputTokens  //一次回复最大Token数量
) {
    public ModelGenerationInput {
        messages = List.copyOf(messages);

        if (messages.isEmpty()) {
            throw new IllegalArgumentException("模型消息列表不能为空");
        }
        if (contentWindows <= 0) {
            throw new IllegalArgumentException("上下文容量必须大于0");
        }
        if (maxOutputTokens <= 0 || maxOutputTokens >= contentWindows) {
            throw new IllegalArgumentException("最大Token数必须大于0，且小于上下文容量");
        }
    }
}
