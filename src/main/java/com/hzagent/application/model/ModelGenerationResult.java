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
        Long generationDurationNanos, //耗时
        Long loadDurationNanos
) {
    public ModelGenerationResult(String content, String finishReason, String model, Long inputTokens, Long outputTokens, Long generationDurationNanos) {
        this(content, finishReason, model, inputTokens, outputTokens, generationDurationNanos, null);
    }
}
