package com.hzagent.application.memory.vector;

import java.util.List;

//记忆索引仓库
public interface MemoryVectorStore {
    //确保记忆存在
    void ensureCollection();

    void updateMemory(MemoryVectorRecord record);

    void deleteMemory(long memoryId);

    //索引检索记忆

    /**
     *
     * @param queryVector  查询向量
     * @param embeddingVersion  模型版本
     * @param limit  最多拿几条
     * @param scoreThreshold  最低相似度
     */
    List<MemorySearchHit> searchMemory(long userId, float[] queryVector, String embeddingVersion, int limit, float scoreThreshold);
}
