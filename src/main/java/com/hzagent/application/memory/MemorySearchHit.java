package com.hzagent.application.memory;

//记忆搜索命中
public record MemorySearchHit(long memoryId, long version, float score) {
}
