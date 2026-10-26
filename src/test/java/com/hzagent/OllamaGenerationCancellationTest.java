package com.hzagent;

import com.hzagent.application.model.GenerationCancellation;
import com.hzagent.application.model.GenerationCancelledException;
import com.hzagent.application.model.ModelGenerationInput;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.infrastructure.ollama.OllamaProperties;
import com.hzagent.infrastructure.ollama.OllamaTextGenerationClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class OllamaGenerationCancellationTest {

    private static final String FIRST_CHUNK = """
            {"message":{"role":"assistant","content":"你好"},"done":false}
            """;

    private static final String DONE_RESPONSE = """
            {"model":"test-model","message":{"role":"assistant","content":""},"done":true,"done_reason":"stop"}
            """;

    @Test
    void cancelsWhileWaitingForResponseHeaders() throws Exception {
        assertCancellation(true);
    }

    @Test
    void cancelsAfterReceivingPartialContent() throws Exception {
        assertCancellation(false);
    }

    private void assertCancellation(boolean beforeHeaders)
            throws Exception {

        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);

        List<String> received = new CopyOnWriteArrayList<>();
        GenerationCancellation cancellation =
                new GenerationCancellation();

        HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0),
                0
        );

        ExecutorService worker =
                Executors.newSingleThreadExecutor();

        try {
            server.createContext("/api/chat", exchange -> {
                try {
                    exchange.getRequestBody()
                            .transferTo(OutputStream.nullOutputStream());

                    if (beforeHeaders) {
                        // 已收到请求，但故意不返回响应头。
                        ready.countDown();

                        if (!releaseServer.await(
                                10, TimeUnit.SECONDS
                        )) {
                            return;
                        }
                    }

                    exchange.getResponseHeaders().set(
                            "Content-Type",
                            "application/x-ndjson; charset=utf-8"
                    );
                    exchange.sendResponseHeaders(200, 0);

                    try (OutputStream output =
                                 exchange.getResponseBody()) {
                        output.write(FIRST_CHUNK.getBytes(
                                StandardCharsets.UTF_8
                        ));
                        output.flush();

                        if (!beforeHeaders) {
                            // 已发送部分正文，但故意不结束响应。
                            if (!releaseServer.await(
                                    10, TimeUnit.SECONDS
                            )) {
                                return;
                            }
                        }

                        output.write(DONE_RESPONSE.getBytes(
                                StandardCharsets.UTF_8
                        ));
                        output.flush();
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } catch (IOException exception) {
                    // 客户端取消后，服务器写出可能失败。
                } finally {
                    exchange.close();
                }
            });

            server.start();

            String baseUrl = "http://127.0.0.1:"
                    + server.getAddress().getPort();

            OllamaTextGenerationClient client =
                    new OllamaTextGenerationClient(
                            new OllamaProperties(baseUrl, "test-model"),
                            JsonMapper.builder().build()
                    );

            ModelGenerationInput request =
                    new ModelGenerationInput(
                            List.of(new ModelMessage("user", "测试")),
                            4096,
                            512
                    );

            Future<ModelGenerationResult> generation =
                    worker.submit(() -> client.streamMessage(
                            request,
                            chunk -> {
                                received.add(chunk);

                                if (!beforeHeaders && !chunk.isEmpty()) {
                                    ready.countDown();
                                }
                            },
                            cancellation
                    ));

            assertTrue(
                    ready.await(5, TimeUnit.SECONDS),
                    "没有进入预期的等待阶段"
            );

            // 必须取消模型控制对象，不能直接取消测试任务，
            // 否则无法证明客户端实现真的支持取消。
            assertTrue(cancellation.cancel());
            assertFalse(cancellation.cancel());

            ExecutionException failure = assertThrows(
                    ExecutionException.class,
                    () -> generation.get(3, TimeUnit.SECONDS)
            );

            assertInstanceOf(
                    GenerationCancelledException.class,
                    failure.getCause()
            );

            assertEquals(
                    beforeHeaders ? "" : "你好",
                    String.join("", received)
            );
        } finally {
            releaseServer.countDown();
            worker.shutdownNow();
            server.stop(0);
        }
    }
}