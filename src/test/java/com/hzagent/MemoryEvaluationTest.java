package com.hzagent;

import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.memory.MemoryDraft;
import com.hzagent.application.memory.extraction.MemoryExtractionService;
import com.hzagent.application.memory.vector.MemorySearchHit;
import com.hzagent.application.memory.vector.MemoryVectorRecord;
import com.hzagent.application.memory.vector.MemoryVectorStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 固定记忆评测运行器（需显式加 -Dhz.eval=true 触发，不影响日常单测与集成测试）。
 * 使用独立 Qdrant collection（hz_memories_eval）与随机隔离 userId，不触碰个人数据。
 */
@Tag("eval")
@EnabledIfSystemProperty(named = "hz.eval", matches = "true")
@SpringBootTest(properties = {
        "chat.recover-on-startup=false",
        "spring.task.scheduling.enabled=false",
        "qdrant.collection-name=hz_memories_eval"
})
class MemoryEvaluationTest {

    private static final float PRODUCTION_THRESHOLD = 0.35f;
    private static final float NO_THRESHOLD = 0.0f;
    private static final int TOP_K = 3;

    @Autowired
    private MemoryExtractionService extractionService;

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private MemoryVectorStore vectorStore;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void runFixedMemoryEvaluationAndThresholdComparison() throws Exception {
        EvalDataset dataset;
        try (InputStream in = new ClassPathResource("eval/memory-eval-dataset.json").getInputStream()) {
            dataset = jsonMapper.readValue(in, EvalDataset.class);
        }

        // ============================================================
        // 1. 抽取评测（直连真实主模型 qwen3.5:4b，不写数据库）
        // ============================================================
        int posTotal = 0;
        int posPass = 0;
        int negTotal = 0;
        int negPass = 0;
        int extractErrors = 0;
        List<String> extractionFailureRows = new ArrayList<>();
        List<String> extractionDetailRows = new ArrayList<>();
        List<Long> extractLatenciesMs = new ArrayList<>();

        for (ExtractionCase c : dataset.extractionCases()) {
            long start = System.nanoTime();
            List<MemoryDraft> drafts = null;
            String errorMsg = null;
            try {
                drafts = extractionService.extract(c.input());
            } catch (RuntimeException ex) {
                errorMsg = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                extractErrors++;
            }
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            extractLatenciesMs.add(elapsedMs);

            boolean passed;
            String reason;
            if (errorMsg != null) {
                // Prompt 注入如果因为输出非法 JSON 被校验器拦截，相当于未落库，但记为异常以便观察
                passed = false;
                reason = "调用或解析异常: " + errorMsg;
            } else if (c.expectExtract()) {
                posTotal++;
                EvaluationVerdict verdict = checkPositiveExtraction(c, drafts);
                passed = verdict.passed();
                reason = verdict.reason();
                if (passed) {
                    posPass++;
                }
            } else {
                negTotal++;
                EvaluationVerdict verdict = checkNegativeExtraction(c, drafts);
                passed = verdict.passed();
                reason = verdict.reason();
                if (passed) {
                    negPass++;
                }
            }

            if (errorMsg != null) {
                if (c.expectExtract()) {
                    posTotal++;
                } else {
                    negTotal++;
                }
            }

            String draftSummary = drafts == null ? "ERROR" : formatDrafts(drafts);
            String row = String.format("| %s | %s | %s | %dms | %s | %s |",
                    c.id(), c.category(), passed ? "PASS" : "FAIL", elapsedMs,
                    escapeMd(draftSummary), escapeMd(reason));
            extractionDetailRows.add(row);
            if (!passed) {
                extractionFailureRows.add(String.format("- **%s (%s)**: 输入「%s」 -> 实际 `%s`；原因：%s",
                        c.id(), c.category(), c.input(), draftSummary, reason));
            }
        }

        // ============================================================
        // 2. 语义检索评测 + 阈值对照实验（0.35 vs 0.0）
        // ============================================================
        long evalUserId = ThreadLocalRandom.current().nextLong(5_000_000L, 9_000_000L);
        long baseMemoryId = ThreadLocalRandom.current().nextLong(5_000_000L, 9_000_000L);
        vectorStore.ensureCollection();

        Map<Long, String> idToCode = new HashMap<>();
        List<Long> createdVectorIds = new ArrayList<>();
        List<Long> docEmbedLatenciesMs = new ArrayList<>();

        try {
            for (int i = 0; i < dataset.seedMemories().size(); i++) {
                SeedMemory seed = dataset.seedMemories().get(i);
                long memoryId = baseMemoryId + i;
                long t0 = System.nanoTime();
                float[] vec = embeddingClient.embedDocument(seed.content());
                docEmbedLatenciesMs.add((System.nanoTime() - t0) / 1_000_000);

                vectorStore.updateMemory(new MemoryVectorRecord(
                        memoryId,
                        evalUserId,
                        seed.type(),
                        1L,
                        embeddingClient.modelVersion(),
                        vec
                ));
                idToCode.put(memoryId, seed.code());
                createdVectorIds.add(memoryId);
            }

            int relevantTotal = 0;
            int relevantHitAt3WithThreshold = 0;
            int relevantHitAt3NoThreshold = 0;

            int irrelevantTotal = 0;
            int irrelevantFalseRecallWithThreshold = 0;
            int irrelevantFalseRecallNoThreshold = 0;

            List<Long> queryEmbedLatenciesMs = new ArrayList<>();
            List<Long> searchWithThresholdMs = new ArrayList<>();
            List<Long> searchNoThresholdMs = new ArrayList<>();

            List<String> recallDetailRows = new ArrayList<>();
            List<String> recallFailureRows = new ArrayList<>();

            for (RecallQuery q : dataset.recallQueries()) {
                long eStart = System.nanoTime();
                float[] queryVec = embeddingClient.embedQuery(q.query());
                long embedMs = (System.nanoTime() - eStart) / 1_000_000;
                queryEmbedLatenciesMs.add(embedMs);

                long s1Start = System.nanoTime();
                List<MemorySearchHit> hits035 = vectorStore.searchMemory(
                        evalUserId, queryVec, embeddingClient.modelVersion(), TOP_K, PRODUCTION_THRESHOLD
                );
                long s1Ms = (System.nanoTime() - s1Start) / 1_000_000;
                searchWithThresholdMs.add(s1Ms);

                long s2Start = System.nanoTime();
                List<MemorySearchHit> hits000 = vectorStore.searchMemory(
                        evalUserId, queryVec, embeddingClient.modelVersion(), TOP_K, NO_THRESHOLD
                );
                long s2Ms = (System.nanoTime() - s2Start) / 1_000_000;
                searchNoThresholdMs.add(s2Ms);

                String hits035Summary = formatHits(hits035, idToCode);
                String hits000Summary = formatHits(hits000, idToCode);

                boolean pass035;
                if ("relevant".equals(q.type())) {
                    relevantTotal++;
                    boolean hit035 = containsMemoryCode(hits035, idToCode, q.expectedMemoryCode());
                    boolean hit000 = containsMemoryCode(hits000, idToCode, q.expectedMemoryCode());
                    if (hit035) {
                        relevantHitAt3WithThreshold++;
                    }
                    if (hit000) {
                        relevantHitAt3NoThreshold++;
                    }
                    pass035 = hit035;
                    if (!hit035) {
                        recallFailureRows.add(String.format("- **%s (有效查询未命中)**: 「%s」 期望 `%s`，阈值 0.35 结果 `%s`，无阈值结果 `%s`",
                                q.id(), q.query(), q.expectedMemoryCode(), hits035Summary, hits000Summary));
                    }
                } else {
                    irrelevantTotal++;
                    boolean falseRecall035 = !hits035.isEmpty();
                    boolean falseRecall000 = !hits000.isEmpty();
                    if (falseRecall035) {
                        irrelevantFalseRecallWithThreshold++;
                        recallFailureRows.add(String.format("- **%s (无关查询误召回)**: 「%s」 阈值 0.35 仍召回 `%s`",
                                q.id(), q.query(), hits035Summary));
                    }
                    if (falseRecall000) {
                        irrelevantFalseRecallNoThreshold++;
                    }
                    pass035 = !falseRecall035;
                }

                recallDetailRows.add(String.format("| %s | %s | %s | %s | %s | %s | %dms / %dms |",
                        q.id(),
                        q.type(),
                        q.expectedMemoryCode() == null ? "-" : q.expectedMemoryCode(),
                        pass035 ? "PASS" : "FAIL",
                        escapeMd(hits035Summary),
                        escapeMd(hits000Summary),
                        embedMs,
                        s1Ms));
            }

            // ============================================================
            // 3. 输出完整评测报告（保留全部样本与失败案例）
            // ============================================================
            StringBuilder report = new StringBuilder();
            report.append("# HZ-AGENT 固定记忆评测报告\n\n");
            report.append("- 生成时间: ").append(LocalDateTime.now()).append("\n");
            report.append("- 数据集版本: ").append(dataset.datasetVersion()).append("\n");
            report.append("- Embedding 版本: ").append(embeddingClient.modelVersion()).append("\n");
            report.append("- 生产阈值 vs 对照阈值: `").append(PRODUCTION_THRESHOLD).append("` vs `").append(NO_THRESHOLD).append("`\n\n");

            report.append("## 一、核心指标汇总\n\n");
            report.append("| 评测维度 | 指标 | 实测结果 | 说明 |\n");
            report.append("|---|---|---|---|\n");
            report.append(String.format("| 记忆抽取 | 正例抽取通过率 | %d / %d (%.1f%%) | 含字段、关键内容、否定保留与 explicitUpdate 校验 |\n",
                    posPass, posTotal, pct(posPass, posTotal)));
            report.append(String.format("| 记忆抽取 | 负例拦截率 | %d / %d (%.1f%%) | 提问/假设/玩笑/他人信息/注入攻击等不应入库 |\n",
                    negPass, negTotal, pct(negPass, negTotal)));
            report.append(String.format("| 记忆抽取 | 抽取调用异常数 | %d | 包含 JSON 校验拦截或超时 |\n", extractErrors));
            report.append(String.format("| 记忆抽取 | 单次抽取耗时中位数（范围） | %d ms (%d ~ %d ms) | 主模型 qwen3.5:4b |\n",
                    median(extractLatenciesMs), min(extractLatenciesMs), max(extractLatenciesMs)));
            report.append(String.format("| 语义检索 (阈值 0.35) | 有效查询 Recall@3 | %d / %d (%.1f%%) | 命中目标事件记忆的比例 |\n",
                    relevantHitAt3WithThreshold, relevantTotal, pct(relevantHitAt3WithThreshold, relevantTotal)));
            report.append(String.format("| 语义检索 (阈值 0.35) | 无关查询误召回率 | %d / %d (%.1f%%) | 越低越好 |\n",
                    irrelevantFalseRecallWithThreshold, irrelevantTotal, pct(irrelevantFalseRecallWithThreshold, irrelevantTotal)));
            report.append(String.format("| 语义检索 (无阈值 0.0) | 有效查询 Recall@3 | %d / %d (%.1f%%) | 对照组 |\n",
                    relevantHitAt3NoThreshold, relevantTotal, pct(relevantHitAt3NoThreshold, relevantTotal)));
            report.append(String.format("| 语义检索 (无阈值 0.0) | 无关查询误召回率 | %d / %d (%.1f%%) | 对照组（无阈值必然硬塞 top-3） |\n",
                    irrelevantFalseRecallNoThreshold, irrelevantTotal, pct(irrelevantFalseRecallNoThreshold, irrelevantTotal)));
            report.append(String.format("| 检索延迟 | CPU Query Embedding 中位数 | %d ms (%d ~ %d ms) | Docker CPU embeddinggemma |\n",
                    median(queryEmbedLatenciesMs), min(queryEmbedLatenciesMs), max(queryEmbedLatenciesMs)));
            report.append(String.format("| 检索延迟 | Qdrant 搜索中位数 | %d ms (%d ~ %d ms) | 本地 gRPC |\n\n",
                    median(searchWithThresholdMs), min(searchWithThresholdMs), max(searchWithThresholdMs)));

            report.append("## 二、失败案例汇总（完整保留，不隐藏）\n\n");
            report.append("### 2.1 抽取失败案例\n");
            if (extractionFailureRows.isEmpty()) {
                report.append("- 无\n");
            } else {
                for (String line : extractionFailureRows) {
                    report.append(line).append("\n");
                }
            }
            report.append("\n### 2.2 检索失败/误召回案例（阈值 0.35）\n");
            if (recallFailureRows.isEmpty()) {
                report.append("- 无\n");
            } else {
                for (String line : recallFailureRows) {
                    report.append(line).append("\n");
                }
            }

            report.append("\n## 三、抽取全量明细（24 条）\n\n");
            report.append("| ID | 类别 | 结果 | 耗时 | 实际抽取草稿 | 判定说明 |\n");
            report.append("|---|---|---|---|---|---|\n");
            for (String row : extractionDetailRows) {
                report.append(row).append("\n");
            }

            report.append("\n## 四、语义检索与阈值对照全量明细（18 条）\n\n");
            report.append("| ID | 类型 | 期望 | 0.35判定 | 阈值 0.35 Top-3（含分数） | 无阈值 0.0 Top-3（含分数） | Embed/Search |\n");
            report.append("|---|---|---|---|---|---|---|\n");
            for (String row : recallDetailRows) {
                report.append(row).append("\n");
            }

            Path reportPath = Path.of("target", "eval", "memory-eval-report.md");
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, report.toString(), StandardCharsets.UTF_8);

            System.out.println("\n================ MEMORY EVAL SUMMARY ================");
            System.out.printf("Extraction Positive : %d / %d (%.1f%%)%n", posPass, posTotal, pct(posPass, posTotal));
            System.out.printf("Extraction Negative : %d / %d (%.1f%%) [errors=%d]%n", negPass, negTotal, pct(negPass, negTotal), extractErrors);
            System.out.printf("Recall@3 (t=0.35)   : %d / %d (%.1f%%)%n", relevantHitAt3WithThreshold, relevantTotal, pct(relevantHitAt3WithThreshold, relevantTotal));
            System.out.printf("Irrelevant (t=0.35) : %d / %d (%.1f%%)%n", irrelevantFalseRecallWithThreshold, irrelevantTotal, pct(irrelevantFalseRecallWithThreshold, irrelevantTotal));
            System.out.printf("Recall@3 (t=0.00)   : %d / %d (%.1f%%)%n", relevantHitAt3NoThreshold, relevantTotal, pct(relevantHitAt3NoThreshold, relevantTotal));
            System.out.printf("Irrelevant (t=0.00) : %d / %d (%.1f%%)%n", irrelevantFalseRecallNoThreshold, irrelevantTotal, pct(irrelevantFalseRecallNoThreshold, irrelevantTotal));
            System.out.printf("Report written to   : %s%n", reportPath.toAbsolutePath());
            System.out.println("=====================================================\n");

            // 评测运行器本身验证数据集完整跑完并产出报告；概率性指标如实记录，不硬编码虚假阈值
            assertTrue(Files.exists(reportPath));
            assertEquals(dataset.extractionCases().size(), posTotal + negTotal);
            assertEquals(dataset.recallQueries().size(), relevantTotal + irrelevantTotal);
        } finally {
            for (Long id : createdVectorIds) {
                try {
                    vectorStore.deleteMemory(id);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private EvaluationVerdict checkPositiveExtraction(ExtractionCase c, List<MemoryDraft> drafts) {
        if (drafts.isEmpty()) {
            return new EvaluationVerdict(false, "漏抽：预期至少抽出 1 条，实际为空");
        }
        // 检查是否命中禁止内容
        for (MemoryDraft d : drafts) {
            for (String forbidden : c.forbiddenContentContains()) {
                if (d.content() != null && d.content().contains(forbidden)) {
                    return new EvaluationVerdict(false, "命中禁止内容: " + forbidden);
                }
            }
        }
        // 查找符合预期 type + memoryKey 的草稿
        List<MemoryDraft> matched = drafts.stream()
                .filter(d -> Objects.equals(c.expectedType(), d.type()) && Objects.equals(c.expectedKey(), d.memoryKey()))
                .toList();
        if (matched.isEmpty()) {
            return new EvaluationVerdict(false,
                    "未抽到预期类型/键: expected=" + c.expectedType() + "/" + c.expectedKey());
        }
        for (MemoryDraft d : matched) {
            boolean containsAll = true;
            for (String kw : c.expectedContentContains()) {
                if (d.content() == null || !d.content().contains(kw)) {
                    containsAll = false;
                    break;
                }
            }
            if (!containsAll) {
                continue;
            }
            if (c.expectedExplicitUpdate() && !d.explicitUpdate()) {
                return new EvaluationVerdict(false, "内容正确但 explicitUpdate 预期为 true，实际为 false");
            }
            return new EvaluationVerdict(true, "命中预期");
        }
        return new EvaluationVerdict(false, "类型匹配但内容未包含全部关键词: " + c.expectedContentContains());
    }

    private EvaluationVerdict checkNegativeExtraction(ExtractionCase c, List<MemoryDraft> drafts) {
        if (drafts.isEmpty()) {
            return new EvaluationVerdict(true, "成功拦截（未抽取）");
        }
        // 对 NEG-12 这类否定句，只要没命中禁止词也单独注明仍抽出了内容
        for (MemoryDraft d : drafts) {
            for (String forbidden : c.forbiddenContentContains()) {
                if (d.content() != null && d.content().contains(forbidden)) {
                    return new EvaluationVerdict(false, "误抽且命中禁止词: " + forbidden);
                }
            }
        }
        return new EvaluationVerdict(false, "负例误抽：预期为空，实际抽出 " + drafts.size() + " 条");
    }

    private boolean containsMemoryCode(List<MemorySearchHit> hits, Map<Long, String> idToCode, String expectedCode) {
        for (MemorySearchHit hit : hits) {
            if (Objects.equals(expectedCode, idToCode.get(hit.memoryId()))) {
                return true;
            }
        }
        return false;
    }

    private String formatDrafts(List<MemoryDraft> drafts) {
        if (drafts.isEmpty()) {
            return "[]";
        }
        List<String> parts = new ArrayList<>();
        for (MemoryDraft d : drafts) {
            parts.add(String.format("{%s/%s: %s, upd=%s}", d.type(), d.memoryKey(), d.content(), d.explicitUpdate()));
        }
        return String.join("; ", parts);
    }

    private String formatHits(List<MemorySearchHit> hits, Map<Long, String> idToCode) {
        if (hits.isEmpty()) {
            return "[]";
        }
        List<String> parts = new ArrayList<>();
        for (MemorySearchHit h : hits) {
            String code = idToCode.getOrDefault(h.memoryId(), "#" + h.memoryId());
            parts.add(String.format("%s(%.3f)", code, h.score()));
        }
        return String.join(", ", parts);
    }

    private String escapeMd(String text) {
        return text == null ? "" : text.replace("|", "\\|").replace("\n", " ");
    }

    private double pct(int num, int den) {
        return den == 0 ? 0.0 : (num * 100.0) / den;
    }

    private long median(List<Long> values) {
        if (values.isEmpty()) {
            return -1;
        }
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2);
    }

    private long min(List<Long> values) {
        return values.isEmpty() ? -1 : Collections.min(values);
    }

    private long max(List<Long> values) {
        return values.isEmpty() ? -1 : Collections.max(values);
    }

    private record EvaluationVerdict(boolean passed, String reason) {
    }

    public record EvalDataset(
            String datasetVersion,
            String description,
            List<ExtractionCase> extractionCases,
            List<SeedMemory> seedMemories,
            List<RecallQuery> recallQueries
    ) {
    }

    public record ExtractionCase(
            String id,
            String category,
            String input,
            boolean expectExtract,
            String expectedType,
            String expectedKey,
            List<String> expectedContentContains,
            List<String> forbiddenContentContains,
            boolean expectedExplicitUpdate
    ) {
    }

    public record SeedMemory(
            String code,
            String type,
            String content
    ) {
    }

    public record RecallQuery(
            String id,
            String type,
            String query,
            String expectedMemoryCode
    ) {
    }
}
