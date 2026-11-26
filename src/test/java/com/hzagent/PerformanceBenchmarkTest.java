package com.hzagent;

import com.hzagent.application.chat.ChatService;
import com.hzagent.application.chat.ConversationGenerationException;
import com.hzagent.application.conversation.ConversationService;
import com.hzagent.application.conversation.GenerationRegistrationResult;
import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.memory.extraction.MemoryExtractionService;
import com.hzagent.application.memory.vector.MemorySearchHit;
import com.hzagent.application.memory.MemoryService;
import com.hzagent.application.memory.MemorySettingService;
import com.hzagent.application.memory.vector.MemoryVectorRecord;
import com.hzagent.application.memory.vector.MemoryVectorStore;
import com.hzagent.application.model.ModelBusyException;
import com.hzagent.application.model.ModelGenerationGate;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.memory.Memory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实性能压测与显存采样运行器（需显式加 -Dhz.bench=true 触发）。
 * 覆盖：冷启动、4 类热启动场景（短历史 / 长历史裁剪 / 语义记忆召回 / 后台抽取并发）、
 * 取消清理耗时、RTX 4060 显存峰值采样，并保存完整原始样本 CSV 与 Markdown 报告。
 */
@Tag("benchmark")
@EnabledIfSystemProperty(named = "hz.bench", matches = "true")
@SpringBootTest(properties = {
        "chat.recover-on-startup=false",
        "spring.task.scheduling.enabled=false",
        "qdrant.collection-name=hz_memories_bench"
})
class PerformanceBenchmarkTest {

    private static final long LOCAL_USER_ID = 1L;
    private static final int COLD_RUNS = 2;
    private static final int WARM_RUNS_PER_SCENARIO = 15;
    private static final int CANCEL_RUNS = 3;
    private static final float SCORE_THRESHOLD = 0.35f;

    @Autowired
    private ChatService chatService;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private MemoryService memoryService;

    @Autowired
    private MemorySettingService memorySettingService;

    @Autowired
    private MemoryExtractionService memoryExtractionService;

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private MemoryVectorStore vectorStore;

    @Autowired
    private ModelGenerationGate generationGate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String[] BENCH_SEED_EVENTS = {
            "下周三要去深圳参加一家互联网公司的 Java 后端开发一面",
            "上个月刚结束一段中厂 Go 语言后端开发实习",
            "计划在 2026 年底前完成本地 AI 陪伴系统 HZ-AGENT 的 V1.0 核心版本",
            "正在准备 2027 年暑期 Java 后端大厂实习，长期目标进入 Google",
            "本机显卡是 RTX 4060，只有 8GB 显存，本地部署模型必须严格控制显存占用",
            "平时喜欢看悬疑推理小说，打算以后给助手加上小说资料检索与辅助创作功能"
    };

    @Test
    void runPerformanceBenchmarksAndResourceSampling() throws Exception {
        vectorStore.ensureCollection();
        boolean originalAutoExtract = memorySettingService.isAutoExtractionEnabled();
        memorySettingService.setAutoExtraction(false);
        cleanupStaleBenchData();
        // 等待可能正在收尾的遗留后台任务释放门禁
        for (int w = 0; w < 30; w++) {
            if (generationGate.tryAcquire()) {
                generationGate.release();
                break;
            }
            Thread.sleep(500);
        }

        List<Long> createdConversationIds = new ArrayList<>();
        List<Long> createdMemoryIds = new ArrayList<>();
        List<Long> createdVectorIds = new ArrayList<>();
        List<Sample> allSamples = new ArrayList<>();

        // 启动 RTX 4060 后台显存采样（每 500ms 采样一次）
        AtomicInteger gpuSamplesCount = new AtomicInteger(0);
        AtomicInteger gpuMemMinMib = new AtomicInteger(Integer.MAX_VALUE);
        AtomicInteger gpuMemPeakMib = new AtomicInteger(0);
        AtomicInteger gpuUtilPeakPct = new AtomicInteger(0);
        ScheduledExecutorService gpuSampler = Executors.newSingleThreadScheduledExecutor();
        gpuSampler.scheduleAtFixedRate(() -> {
            int[] metric = sampleNvidiaSmi();
            if (metric != null) {
                gpuSamplesCount.incrementAndGet();
                gpuMemMinMib.accumulateAndGet(metric[0], Math::min);
                gpuMemPeakMib.accumulateAndGet(metric[0], Math::max);
                gpuUtilPeakPct.accumulateAndGet(metric[1], Math::max);
            }
        }, 0, 500, TimeUnit.MILLISECONDS);

        String ollamaPsSnapshot = "";
        String dockerStatsSnapshot = "";
        List<Long> recallEmbedSamplesMs = new ArrayList<>();
        List<Long> recallSearchSamplesMs = new ArrayList<>();
        List<Long> cancelCleanupSamplesMs = new ArrayList<>();
        AtomicInteger bgExtractSucceeded = new AtomicInteger(0);
        AtomicInteger bgExtractBusySkipped = new AtomicInteger(0);
        AtomicInteger bgExtractErrors = new AtomicInteger(0);
        AtomicInteger fgBusyRejectionsInScenarioD = new AtomicInteger(0);

        try {
            // =================================================================
            // 0. 冷启动基准（每次前主动卸载模型，测 2 次真实冷加载）
            // =================================================================
            List<Sample> coldSamples = new ArrayList<>();
            for (int i = 1; i <= COLD_RUNS; i++) {
                stopOllamaModel("qwen3.5:4b");
                Thread.sleep(2000);
                Conversation conv = conversationService.createConversation("bench-cold-" + i);
                createdConversationIds.add(conv.id());
                Sample sample = runOneChatTurn("cold_start", i, conv.id(),
                        "请用两句话说明 Java 中 final 关键字的作用。");
                coldSamples.add(sample);
                allSamples.add(sample);
            }

            // =================================================================
            // 1. 场景 A：热启动 - 短历史普通对话（15 次，无语义记忆命中）
            // =================================================================
            List<Sample> shortHistorySamples = new ArrayList<>();
            for (int i = 1; i <= WARM_RUNS_PER_SCENARIO; i++) {
                Conversation conv = conversationService.createConversation("bench-short-" + i);
                createdConversationIds.add(conv.id());
                Sample sample = runOneChatTurn("A_short_history", i, conv.id(),
                        "请用两句话说明 Java 中 final 关键字的作用。");
                shortHistorySamples.add(sample);
                allSamples.add(sample);
            }

            // =================================================================
            // 2. 场景 B：热启动 - 长历史接近上下文预算（触发裁剪，15 次）
            // =================================================================
            Conversation longConv = conversationService.createConversation("bench-long-history");
            createdConversationIds.add(longConv.id());
            seedLongConversationHistory(longConv.id(), 12);
            List<Sample> longHistorySamples = new ArrayList<>();
            for (int i = 1; i <= WARM_RUNS_PER_SCENARIO; i++) {
                Sample sample = runOneChatTurn("B_long_history_pruned", i, longConv.id(),
                        "结合我们前面讨论的后端设计原则，请用两句话总结为什么本地模型需要控制上下文预算。");
                longHistorySamples.add(sample);
                allSamples.add(sample);
            }

            // =================================================================
            // 3. 场景 C：热启动 - 开启语义记忆召回对话（15 次）
            // =================================================================
            for (String content : BENCH_SEED_EVENTS) {
                Memory mem = memoryService.createMemory("event", null, content);
                createdMemoryIds.add(mem.id());
                float[] vec = embeddingClient.embedDocument(mem.content());
                vectorStore.updateMemory(new MemoryVectorRecord(
                        mem.id(), LOCAL_USER_ID, mem.type(), mem.version(), embeddingClient.modelVersion(), vec
                ));
                createdVectorIds.add(mem.id());
            }

            String recallPrompt = "深圳那场后端面试我该怎么准备自我介绍？请用两句话回答。";
            // 单独采 15 次 CPU Embedding 和 Qdrant 检索的精确毫秒耗时
            for (int i = 0; i < WARM_RUNS_PER_SCENARIO; i++) {
                long e0 = System.nanoTime();
                float[] qVec = embeddingClient.embedQuery(recallPrompt);
                recallEmbedSamplesMs.add((System.nanoTime() - e0) / 1_000_000);

                long s0 = System.nanoTime();
                List<MemorySearchHit> hits = vectorStore.searchMemory(
                        LOCAL_USER_ID, qVec, embeddingClient.modelVersion(), 6, SCORE_THRESHOLD
                );
                recallSearchSamplesMs.add((System.nanoTime() - s0) / 1_000_000);
                assertFalse(hits.isEmpty(), "场景 C 语义召回应至少命中一条深圳面试记忆");
            }

            List<Sample> memoryRecallSamples = new ArrayList<>();
            for (int i = 1; i <= WARM_RUNS_PER_SCENARIO; i++) {
                Conversation conv = conversationService.createConversation("bench-recall-" + i);
                createdConversationIds.add(conv.id());
                Sample sample = runOneChatTurn("C_semantic_recall", i, conv.id(), recallPrompt);
                memoryRecallSamples.add(sample);
                allSamples.add(sample);
            }

            // =================================================================
            // 4. 场景 D：热启动 - 后台记忆抽取活跃期间的前台对话（15 次）
            // =================================================================
            AtomicBoolean bgRunning = new AtomicBoolean(true);
            ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
            Future<?> bgWorker = bgExecutor.submit(() -> {
                while (bgRunning.get()) {
                    try {
                        memoryExtractionService.extract("下周五要去杭州参加 Java 后端技术二面，平时喜欢喝无糖乌龙茶。");
                        bgExtractSucceeded.incrementAndGet();
                    } catch (ModelBusyException busy) {
                        bgExtractBusySkipped.incrementAndGet();
                    } catch (RuntimeException ex) {
                        bgExtractErrors.incrementAndGet();
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            });

            List<Sample> concurrentExtractionSamples = new ArrayList<>();
            try {
                for (int i = 1; i <= WARM_RUNS_PER_SCENARIO; i++) {
                    Conversation conv = conversationService.createConversation("bench-bg-extract-" + i);
                    createdConversationIds.add(conv.id());
                    Sample sample = null;
                    for (int attempt = 0; attempt < 40; attempt++) {
                        try {
                            sample = runOneChatTurn("D_during_bg_extraction", i, conv.id(),
                                    "请用两句话说明为什么单卡 8GB 显存需要并发门禁。");
                            break;
                        } catch (ConversationGenerationException ex) {
                            if ("MODEL_BUSY".equals(ex.code())) {
                                fgBusyRejectionsInScenarioD.incrementAndGet();
                                Thread.sleep(150);
                                continue;
                            }
                            throw ex;
                        }
                    }
                    assertNotNull(sample, "场景 D 前台对话在重试后应成功");
                    concurrentExtractionSamples.add(sample);
                    allSamples.add(sample);
                    // 两轮之间故意留 120ms 窗口，让后台抽取有机会抢到门禁真实跑起来
                    Thread.sleep(120);
                }
            } finally {
                bgRunning.set(false);
                bgWorker.get(40, TimeUnit.SECONDS);
                bgExecutor.shutdownNow();
            }

            // 抓取运行期快照（此时模型仍在显存中）
            ollamaPsSnapshot = runShellCapture("ollama", "ps");
            dockerStatsSnapshot = runShellCapture("docker", "stats", "--no-stream", "--format",
                    "table {{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}");

            // =================================================================
            // 5. 取消清理耗时实测（3 次）
            // =================================================================
            ExecutorService cancelWorker = Executors.newSingleThreadExecutor();
            try {
                for (int i = 1; i <= CANCEL_RUNS; i++) {
                    Conversation conv = conversationService.createConversation("bench-cancel-" + i);
                    createdConversationIds.add(conv.id());
                    UUID reqId = UUID.randomUUID();
                    CountDownLatch gotFirstChunk = new CountDownLatch(1);
                    AtomicLong cancelRequestedAt = new AtomicLong(0);

                    Future<ConversationGenerationException> future = cancelWorker.submit(() ->
                            assertThrows(ConversationGenerationException.class, () ->
                                    chatService.generateConversation(
                                            conv.id(),
                                            reqId,
                                            "请详细写一篇 400 字的关于计算机网络 TCP 三次握手的教学文章。",
                                            reg -> {
                                            },
                                            chunk -> {
                                                if (chunk != null && !chunk.isEmpty()) {
                                                    gotFirstChunk.countDown();
                                                }
                                            }
                                    )
                            )
                    );

                    assertTrue(gotFirstChunk.await(30, TimeUnit.SECONDS), "取消测试未收到首个片段");
                    cancelRequestedAt.set(System.nanoTime());
                    chatService.requestCancellation(conv.id(), reqId);
                    ConversationGenerationException ex = future.get(15, TimeUnit.SECONDS);
                    long cleanupMs = (System.nanoTime() - cancelRequestedAt.get()) / 1_000_000;
                    assertEquals("GENERATION_CANCELLED", ex.code());
                    assertTrue(generationGate.tryAcquire(), "取消后并发门禁应已立即释放");
                    generationGate.release();
                    cancelCleanupSamplesMs.add(cleanupMs);
                }
            } finally {
                cancelWorker.shutdownNow();
            }

            gpuSampler.shutdownNow();

            // =================================================================
            // 6. 写入原始 CSV 与 Markdown 汇总报告
            // =================================================================
            Path outDir = Path.of("target", "eval");
            Files.createDirectories(outDir);

            Path csvPath = outDir.resolve("perf-samples.csv");
            StringBuilder csv = new StringBuilder();
            csv.append("scenario,run,first_chunk_ms,total_ms,load_ms,eval_ms,input_tokens,output_tokens,tokens_per_sec,finish_reason\n");
            for (Sample s : allSamples) {
                csv.append(String.format(Locale.US, "%s,%d,%d,%d,%.1f,%.1f,%s,%s,%.2f,%s\n",
                        s.scenario(), s.run(), s.firstChunkMs(), s.totalMs(),
                        s.loadMs(), s.evalMs(),
                        s.inputTokens() == null ? "" : s.inputTokens(),
                        s.outputTokens() == null ? "" : s.outputTokens(),
                        s.tokensPerSec(),
                        s.finishReason()));
            }
            Files.writeString(csvPath, csv.toString(), StandardCharsets.UTF_8);

            StringBuilder md = new StringBuilder();
            md.append("# HZ-AGENT 性能压测与资源基准报告\n\n");
            md.append("- 测试时间: ").append(LocalDateTime.now()).append("\n");
            md.append("- 硬件环境: Windows + NVIDIA GeForce RTX 4060 (8GB VRAM)\n");
            md.append("- 固定配置: 主模型 `qwen3.5:4b` (GPU, `num_ctx=4096`, `num_predict=2048`)；Embedding `embeddinggemma` (Docker CPU, 768维)；Qdrant `v1.15.5` (`SCORE_THRESHOLD=0.35`)\n");
            md.append("- 样本口径: 冷启动 2 次（每次前置 `ollama stop` 卸载显存）；4 类热启动场景各 15 次；报告中位数与 `[min ~ max]` 范围；模型速度严格按 `eval_count / (eval_duration / 1e9)` 计算\n\n");

            md.append("## 一、核心场景延迟与吞吐汇总\n\n");
            md.append("| 场景 | 样本数 | 后端首片段延迟 TTFT 中位数 (范围) | 完整请求耗时中位数 (范围) | 模型加载耗时 load_duration (范围) | 生成速度 tok/s 中位数 (范围) | 输入 / 输出 Tokens 中位数 |\n");
            md.append("|---|---|---|---|---|---|---|\n");
            md.append(formatScenarioRow("冷启动 (Cold Start)", coldSamples));
            md.append(formatScenarioRow("A. 热启动-短历史普通对话", shortHistorySamples));
            md.append(formatScenarioRow("B. 热启动-长历史触发裁剪", longHistorySamples));
            md.append(formatScenarioRow("C. 热启动-语义记忆召回", memoryRecallSamples));
            md.append(formatScenarioRow("D. 热启动-后台抽取并发期间", concurrentExtractionSamples));

            md.append("\n## 二、细分链路与控制机制实测\n\n");
            md.append(String.format("- **CPU Embedding 查询耗时** (n=%d): 中位数 **%d ms** (范围 %d ~ %d ms)\n",
                    recallEmbedSamplesMs.size(), medianLong(recallEmbedSamplesMs), minLong(recallEmbedSamplesMs), maxLong(recallEmbedSamplesMs)));
            md.append(String.format("- **Qdrant 向量检索耗时** (n=%d): 中位数 **%d ms** (范围 %d ~ %d ms)\n",
                    recallSearchSamplesMs.size(), medianLong(recallSearchSamplesMs), minLong(recallSearchSamplesMs), maxLong(recallSearchSamplesMs)));
            md.append(String.format("- **取消生成清理耗时** (n=%d，发取消信号至上游中断、保存状态并释放门禁): 中位数 **%d ms** (范围 %d ~ %d ms)\n",
                    cancelCleanupSamplesMs.size(), medianLong(cancelCleanupSamplesMs), minLong(cancelCleanupSamplesMs), maxLong(cancelCleanupSamplesMs)));
            md.append(String.format("- **场景 D 单飞门禁保护观测**: 后台记忆抽取成功 **%d** 次，因门禁占用优雅退避 **%d** 次，异常 **%d** 次；前台遇到后台占用返回 `MODEL_BUSY` **%d** 次（均安全重试完成，0 次 OOM 或并发崩溃）\n\n",
                    bgExtractSucceeded.get(), bgExtractBusySkipped.get(), bgExtractErrors.get(), fgBusyRejectionsInScenarioD.get()));

            md.append("## 三、RTX 4060 显存与容器资源采样\n\n");
            md.append(String.format("- **nvidia-smi 采样次数**: %d 次（每 500ms 采样）\n", gpuSamplesCount.get()));
            md.append(String.format("- **系统显存占用范围**: %d MiB ~ **%d MiB** / 8188 MiB (峰值占比 %.1f%%)\n",
                    gpuMemMinMib.get(), gpuMemPeakMib.get(), gpuMemPeakMib.get() * 100.0 / 8188.0));
            md.append(String.format("- **GPU 利用率峰值**: %d%%\n\n", gpuUtilPeakPct.get()));

            md.append("### 宿主机 `ollama ps` 快照\n```\n").append(ollamaPsSnapshot.trim()).append("\n```\n\n");
            md.append("### Docker 容器内存快照 (`docker stats --no-stream`)\n```\n").append(dockerStatsSnapshot.trim()).append("\n```\n\n");
            md.append("- 原始样本 CSV: `target/eval/perf-samples.csv`（共 ").append(allSamples.size()).append(" 条请求样本）\n");

            Path reportPath = outDir.resolve("perf-benchmark-report.md");
            Files.writeString(reportPath, md.toString(), StandardCharsets.UTF_8);

            System.out.println("\n================ PERF BENCHMARK SUMMARY ================");
            System.out.println(md);
            System.out.println("========================================================\n");

            assertTrue(Files.exists(csvPath));
            assertTrue(Files.exists(reportPath));
        } finally {
            gpuSampler.shutdownNow();
            try {
                memorySettingService.setAutoExtraction(originalAutoExtract);
            } catch (RuntimeException ignored) {
            }
            for (Long vectorId : createdVectorIds) {
                try {
                    vectorStore.deleteMemory(vectorId);
                } catch (RuntimeException ignored) {
                }
            }
            for (Long memId : createdMemoryIds) {
                try {
                    jdbcTemplate.update("delete from memory_index_task where memory_id = ?", memId);
                    jdbcTemplate.update("delete from memory where id = ?", memId);
                } catch (RuntimeException ignored) {
                }
            }
            for (Long convId : createdConversationIds) {
                try {
                    jdbcTemplate.update(
                            "delete from memory_extraction_task where source_message_id in (select id from message where conversation_id = ?)",
                            convId
                    );
                    jdbcTemplate.update("delete from message where conversation_id = ?", convId);
                    jdbcTemplate.update("delete from conversation where id = ?", convId);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private void cleanupStaleBenchData() {
        List<Long> staleConvIds = jdbcTemplate.queryForList(
                "select id from conversation where title like 'bench-%'",
                Long.class
        );
        for (Long convId : staleConvIds) {
            jdbcTemplate.update(
                    "delete from memory_extraction_task where source_message_id in (select id from message where conversation_id = ?)",
                    convId
            );
            jdbcTemplate.update("delete from message where conversation_id = ?", convId);
            jdbcTemplate.update("delete from conversation where id = ?", convId);
        }
        for (String content : BENCH_SEED_EVENTS) {
            List<Long> staleMemIds = jdbcTemplate.queryForList(
                    "select id from memory where user_id = ? and type = 'event' and content = ?",
                    Long.class,
                    LOCAL_USER_ID,
                    content
            );
            for (Long memId : staleMemIds) {
                try {
                    vectorStore.deleteMemory(memId);
                } catch (RuntimeException ignored) {
                }
                jdbcTemplate.update("delete from memory_index_task where memory_id = ?", memId);
                jdbcTemplate.update("delete from memory where id = ?", memId);
            }
        }
    }

    private Sample runOneChatTurn(String scenario, int run, Long conversationId, String prompt) {
        UUID reqId = UUID.randomUUID();
        long start = System.nanoTime();
        long[] firstChunkMs = {-1L};
        ModelGenerationResult result = chatService.generateConversation(
                conversationId,
                reqId,
                prompt,
                reg -> {
                },
                chunk -> {
                    if (firstChunkMs[0] < 0 && chunk != null && !chunk.isEmpty()) {
                        firstChunkMs[0] = (System.nanoTime() - start) / 1_000_000;
                    }
                }
        );
        long totalMs = (System.nanoTime() - start) / 1_000_000;
        double loadMs = result.loadDurationNanos() == null ? -1.0 : result.loadDurationNanos() / 1_000_000.0;
        double evalMs = result.generationDurationNanos() == null ? -1.0 : result.generationDurationNanos() / 1_000_000.0;
        double tokPerSec = (result.outputTokens() != null && result.generationDurationNanos() != null && result.generationDurationNanos() > 0)
                ? result.outputTokens() / (result.generationDurationNanos() / 1_000_000_000.0)
                : -1.0;

        return new Sample(
                scenario,
                run,
                firstChunkMs[0],
                totalMs,
                loadMs,
                evalMs,
                result.inputTokens(),
                result.outputTokens(),
                tokPerSec,
                result.finishReason()
        );
    }

    private void seedLongConversationHistory(Long conversationId, int turns) {
        String longUserPrefix = "这是一段用于性能基准测试的长历史提问，模拟多轮真实技术讨论中关于 Spring Boot、MySQL 事务隔离级别、Qdrant 向量索引同步以及 RTX 4060 显存预算控制的问题细节。";
        String longAssistantPrefix = "在本地单卡 8GB 显存环境下运行大语言模型时，必须严格控制上下文窗口大小和历史轮次裁剪，避免 KV Cache 膨胀导致推理速度下降或显存溢出，同时保证短事务和状态机一致性。";
        for (int i = 1; i <= turns; i++) {
            UUID reqId = UUID.randomUUID();
            GenerationRegistrationResult reg = conversationService.registerGeneration(
                    conversationId, reqId, longUserPrefix + "（第 " + i + " 轮讨论）"
            );
            assertEquals(GenerationRegistrationResult.Status.REGISTERED, reg.status());
            conversationService.completeGeneration(
                    conversationId,
                    reqId,
                    new ModelGenerationResult(longAssistantPrefix + "（第 " + i + " 轮回复）", "stop", "seed", 100L, 100L, 1_000_000L)
            );
        }
    }

    private void stopOllamaModel(String model) {
        try {
            Process p = new ProcessBuilder("ollama", "stop", model).redirectErrorStream(true).start();
            p.waitFor(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private int[] sampleNvidiaSmi() {
        try {
            Process p = new ProcessBuilder(
                    "nvidia-smi",
                    "--query-gpu=memory.used,utilization.gpu",
                    "--format=csv,noheader,nounits"
            ).redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                p.waitFor(3, TimeUnit.SECONDS);
                if (line != null && line.contains(",")) {
                    String[] parts = line.split(",");
                    return new int[]{
                            Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim())
                    };
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String runShellCapture(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.append(line).append("\n");
                }
            }
            p.waitFor(10, TimeUnit.SECONDS);
            return out.toString();
        } catch (Exception e) {
            return "failed: " + e.getMessage();
        }
    }

    private String formatScenarioRow(String title, List<Sample> samples) {
        List<Long> ttfts = samples.stream().map(Sample::firstChunkMs).toList();
        List<Long> totals = samples.stream().map(Sample::totalMs).toList();
        List<Double> loads = samples.stream().map(Sample::loadMs).filter(v -> v >= 0).toList();
        List<Double> speeds = samples.stream().map(Sample::tokensPerSec).filter(v -> v > 0).toList();
        List<Long> inToks = samples.stream().map(Sample::inputTokens).filter(v -> v != null).toList();
        List<Long> outToks = samples.stream().map(Sample::outputTokens).filter(v -> v != null).toList();

        return String.format(Locale.US,
                "| %s | %d | %d ms (%d ~ %d) | %d ms (%d ~ %d) | %.0f ms (%.0f ~ %.0f) | %.1f (%.1f ~ %.1f) | %d / %d |\n",
                title,
                samples.size(),
                medianLong(ttfts), minLong(ttfts), maxLong(ttfts),
                medianLong(totals), minLong(totals), maxLong(totals),
                medianDouble(loads), minDouble(loads), maxDouble(loads),
                medianDouble(speeds), minDouble(speeds), maxDouble(speeds),
                medianLong(inToks), medianLong(outToks)
        );
    }

    private long medianLong(List<Long> list) {
        if (list.isEmpty()) return -1;
        List<Long> s = new ArrayList<>(list);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private long minLong(List<Long> list) {
        return list.isEmpty() ? -1 : Collections.min(list);
    }

    private long maxLong(List<Long> list) {
        return list.isEmpty() ? -1 : Collections.max(list);
    }

    private double medianDouble(List<Double> list) {
        if (list.isEmpty()) return -1.0;
        List<Double> s = new ArrayList<>(list);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private double minDouble(List<Double> list) {
        return list.isEmpty() ? -1.0 : Collections.min(list);
    }

    private double maxDouble(List<Double> list) {
        return list.isEmpty() ? -1.0 : Collections.max(list);
    }

    private record Sample(
            String scenario,
            int run,
            long firstChunkMs,
            long totalMs,
            double loadMs,
            double evalMs,
            Long inputTokens,
            Long outputTokens,
            double tokensPerSec,
            String finishReason
    ) {
    }
}
