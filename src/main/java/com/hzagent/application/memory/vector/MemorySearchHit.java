package com.hzagent.application.memory.vector;

//记忆搜索命中
public record MemorySearchHit(long memoryId, long version, float score) {
}
