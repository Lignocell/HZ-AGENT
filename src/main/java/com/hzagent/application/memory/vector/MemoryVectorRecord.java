package com.hzagent.application.memory.vector;

//记忆索引存入
public record MemoryVectorRecord(
        long memoryId,
        long userId,
        String type,
        long version,
        String embeddingVersion,
        float[] vector) {
}
