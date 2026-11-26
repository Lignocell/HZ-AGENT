package com.hzagent.application.memory.vector;

import com.hzagent.domain.memory.Memory;
import com.hzagent.infrastructure.database.memory.MemoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import com.hzagent.application.memory.MemoryService;

/**
 * 聊天前组装记忆：固定画像是最高优先级+Qdrant召回语义补充+MySQL回查校验
 */
@Service
public class MemoryRecallService {


    private static final Logger log = LoggerFactory.getLogger(MemoryRecallService.class);

    private static final long LOCAL_USER_ID = 1L;
    private static final int SEARCH_CANDIDATE_LIMIT = 6;
    private static final int MAX_RECALLED_MEMORIES = 3;
    private static final float SCORE_THRESHOLD = 0.35f;

    private final MemoryService memoryService;
    private final MemoryRepository memoryRepository;
    private final EmbeddingClient embeddingClient;
    private final MemoryVectorStore vectorStore;

    public MemoryRecallService(MemoryService memoryService, MemoryRepository memoryRepository, EmbeddingClient embeddingClient, MemoryVectorStore vectorStore) {
        this.memoryService = memoryService;
        this.memoryRepository = memoryRepository;
        this.embeddingClient = embeddingClient;
        this.vectorStore = vectorStore;
    }

    public List<Memory> recallMemory(String userMessage) {
        //先放固定画像
        List<Memory> result = new ArrayList<>(memoryService.listActiveContextMemories());
        if (userMessage == null || userMessage.isBlank()) {
            return result;
        }
        //记录固定画像的id，等Qdrant查询后筛选取出已经存放好的记忆
        Set<Long> seenIds = new HashSet<>();
        for (Memory memory : result) {
            seenIds.add(memory.id());
        }

        //个人信息条数
        int profileCount = result.size();
        long embedMs = -1L;
        long searchMs = -1L;
        long recallCount = 0;
        try {
            //去Qdrant查询
            long embedStart = System.nanoTime();
            float[] queryVector = embeddingClient.embedQuery(userMessage);
            embedMs = (System.nanoTime() - embedStart) / 1000000;
            long searchStart = System.nanoTime();
            List<MemorySearchHit> hits = vectorStore.searchMemory(
                    LOCAL_USER_ID, queryVector, embeddingClient.modelVersion(), SEARCH_CANDIDATE_LIMIT, SCORE_THRESHOLD
            );
            searchMs = (System.nanoTime() - searchStart) / 1000000;
            if (hits.isEmpty()) {
                log.info("Memory recall completed: profileCount={}, semanticCount=0, embedMs={}, searchMs={}, degraded=false",
                        profileCount, embedMs, searchMs);
                return result;
            }
            //筛选已经存在在固定画像的记忆
            List<Long> candidateIds = new ArrayList<>();
            for (MemorySearchHit hit : hits) {
                if (!seenIds.contains(hit.memoryId())) {
                    candidateIds.add(hit.memoryId());
                }
            }
            if (candidateIds.isEmpty()) {
                log.info("Memory recall completed: profileCount={}, semanticCount=0, embedMs={}, searchMs={}, degraded=false",
                        profileCount, embedMs, searchMs);
                return result;
            }
            //回查MySQL记忆
            List<Memory> activeMemories = memoryRepository.findActiveByIds(candidateIds, LOCAL_USER_ID);
            Map<Long, Memory> activeById = new HashMap<>();
            for (Memory memory : activeMemories) {
                activeById.put(memory.id(), memory);
            }
            //MySQL返回的是按照ID排序的，并不是相似度排序，我们需要按照相关度返回
            for (MemorySearchHit hit : hits) {
                if (seenIds.contains(hit.memoryId())) {
                    continue;
                }
                //通过hit来保序，hit的排序是相似度排序
                Memory current = activeById.get(hit.memoryId());
                if (current == null || !Objects.equals(current.version(), hit.version())) {
                    continue;
                }
                result.add(current);
                seenIds.add(current.id());
                recallCount++;
                if (recallCount >= MAX_RECALLED_MEMORIES) {
                    break;
                }
            }
            log.info("Memory recall completed: profileCount={}, semanticCount={}, embedMs={}, searchMs={}, degraded=false",
                    profileCount, recallCount, embedMs, searchMs);
        } catch (RuntimeException exception) {
            log.warn("Semantic memory recall degraded to profile-only: profileCount={}, embedMs={}, searchMs={}, errorType={}, message={}",
                    profileCount, embedMs, searchMs, exception.getClass().getSimpleName(), exception.getMessage());
        }
        return result;
    }
}
