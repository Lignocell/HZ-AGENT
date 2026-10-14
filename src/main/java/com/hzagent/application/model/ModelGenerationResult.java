package com.hzagent.application.model;

/**
 * AI生成的结果
 */
public record ModelGenerationResult(
        String content,
        String finishReason,  //生成结束原因
        String model,
        Long inputTokens,
        Long outputTokens,
        Long generationDurationTime  //耗时
) {
}
