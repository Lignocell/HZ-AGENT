package com.hzagent;

import com.hzagent.application.memory.EmbeddingClient;
import com.hzagent.application.memory.MemorySearchHit;
import com.hzagent.application.memory.MemoryVectorRecord;
import com.hzagent.application.memory.MemoryVectorStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest(properties = {
        "chat.recover-on-startup=false",
        "qdrant.collection-name=hz_memories_test"
})
class VectorStoreIntegrationTest {

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private MemoryVectorStore vectorStore;

    @Test
    void embedsUpsertsSearchesAndDeletesMemory() {
        vectorStore.ensureCollection();

        float[] docVector = embeddingClient.embedDocument("下周三要参加腾讯后端一面");
        assertEquals(768, docVector.length);

        vectorStore.updateMemory(new MemoryVectorRecord(
                90001L,
                1L,
                "event",
                1L,
                embeddingClient.modelVersion(),
                docVector
        ));

        float[] relevantQuery = embeddingClient.embedQuery("腾讯的后台开发面试要注意什么");
        List<MemorySearchHit> hits = vectorStore.searchMemory(
                1L, relevantQuery, embeddingClient.modelVersion(), 6, 0.35f
        );
        assertTrue(hits.stream().anyMatch(hit -> hit.memoryId() == 90001L && hit.version() == 1L));

        float[] unrelatedQuery = embeddingClient.embedQuery("今天晚饭吃什么好");
        List<MemorySearchHit> unrelatedHits = vectorStore.searchMemory(
                1L, unrelatedQuery, embeddingClient.modelVersion(), 6, 0.35f
        );
        assertTrue(unrelatedHits.stream().noneMatch(hit -> hit.memoryId() == 90001L));

        vectorStore.deleteMemory(90001L);

        List<MemorySearchHit> afterDelete = vectorStore.searchMemory(
                1L, relevantQuery, embeddingClient.modelVersion(), 6, 0.35f
        );
        assertTrue(afterDelete.stream().noneMatch(hit -> hit.memoryId() == 90001L));
    }
}
