package com.hzagent.application.model;

import java.util.List;
import java.util.Map;

/**
 *
 * 封装用户调用AI的信息，交给模型客户端（输入给模型）
 *
 * @param contentWindows  模型上下文容量
 * @param maxOutputTokens 一次性回复最大Token的数量
 * @param outputSchema    输出格式要求
 * @param temperature     温度，即AI回复的自由度
 */
public record ModelGenerationInput(
        List<ModelMessage> messages,
        int contentWindows,
        int maxOutputTokens,
        Map<String, Object> outputSchema,
        Double temperature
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
        if (outputSchema != null) {
            outputSchema = Map.copyOf(outputSchema);
        }
        if (temperature != null && (!Double.isFinite(temperature) || temperature < 0)) {
            throw new IllegalArgumentException("temperature必须是非负有限数");
        }
    }

    public ModelGenerationInput(List<ModelMessage> messages, int contentWindows, int maxOutputTokens) {
        this(messages, contentWindows, maxOutputTokens, null, null);
    }
}
