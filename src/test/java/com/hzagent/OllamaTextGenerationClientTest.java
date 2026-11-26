package com.hzagent;

import com.hzagent.application.model.ModelGenerationInput;
import com.hzagent.application.model.ModelGenerationResult;
import com.hzagent.application.model.ModelInvocationException;
import com.hzagent.application.model.ModelMessage;
import com.hzagent.infrastructure.ollama.OllamaProperties;
import com.hzagent.infrastructure.ollama.OllamaTextGenerationClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;


class OllamaTextGenerationClientTest {

    private static final String PARTIAL_RESPONSE = """
            {"message":{"role":"assistant","content":"你"},"done":false}
            {"message":{"role":"assistant","content":"好"},"done":false}
            """;

    private static final String COMPLETED_RESPONSE = """
            {"model":"test-model","message":{"role":"assistant","content":""},"done":true,"done_reason":"stop","prompt_eval_count":12,"eval_count":2,"eval_duration":1000000000,"load_duration":250000000}
            """;

    @Test
    void returnsCompleteReplyAndStatsWhenDoneArrives() throws IOException {
        List<String> received = new ArrayList<>();

        ModelGenerationResult result = callWithFakeOllama(
                PARTIAL_RESPONSE + COMPLETED_RESPONSE,
                received::add
        );

        assertEquals("你好", String.join("", received));
        assertEquals("你好", result.content());
        assertEquals("stop", result.finishReason());
        assertEquals("test-model", result.model());
        assertEquals(Long.valueOf(12), result.inputTokens());
        assertEquals(Long.valueOf(2), result.outputTokens());
        assertEquals(
                Long.valueOf(1_000_000_000L),
                result.generationDurationNanos()
        );
        assertEquals(
                Long.valueOf(250_000_000L),
                result.loadDurationNanos()
        );
    }

    @Test
    void rejectsEofWithoutDone() {
        ModelInvocationException exception = assertStreamFailure("");

        assertTrue(exception.getMessage().contains("done"));
    }

    @Test
    void rejectsInvalidJson() {
        ModelInvocationException exception =
                assertStreamFailure("not-json\n");

        assertNotNull(exception.getCause());
    }

    @Test
    void rejectsErrorEvent() {
        ModelInvocationException exception = assertStreamFailure(
                "{\"error\":\"simulated model failure\"}\n"
        );

        assertTrue(exception.getMessage().contains("生成错误"));
    }

    @Test
    void rejectsUnreachableServer() throws IOException {
        int unusedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }

        OllamaTextGenerationClient client = new OllamaTextGenerationClient(
                new OllamaProperties("http://127.0.0.1:" + unusedPort, "test-model"),
                JsonMapper.builder().build()
        );
        ModelGenerationInput request = new ModelGenerationInput(
                List.of(new ModelMessage("user", "测试不可达")),
                4096,
                512
        );

        ModelInvocationException streamError = assertThrows(
                ModelInvocationException.class,
                () -> client.streamMessage(request, chunk -> {
                })
        );
        assertNotNull(streamError.getCause());

        ModelInvocationException syncError = assertThrows(
                ModelInvocationException.class,
                () -> client.sendMessage(request)
        );
        assertNotNull(syncError.getCause());
    }

    private ModelInvocationException assertStreamFailure(String suffix) {
        List<String> received = new ArrayList<>();

        ModelInvocationException exception = assertThrows(
                ModelInvocationException.class,
                () -> callWithFakeOllama(
                        PARTIAL_RESPONSE + suffix,
                        received::add
                )
        );

        // 后面失败，也不能丢掉此前已通过回调交付的文字。
        assertEquals("你好", String.join("", received));

        return exception;
    }

    private ModelGenerationResult callWithFakeOllama(
            String responseBody,
            Consumer<String> onChunk
    ) throws IOException {
        HttpServer fakeOllama = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0),
                0
        );

        try {
            fakeOllama.createContext("/api/chat", exchange -> {
                try {
                    exchange.getRequestBody()
                            .transferTo(OutputStream.nullOutputStream());

                    exchange.getResponseHeaders().set(
                            "Content-Type",
                            "application/x-ndjson; charset=utf-8"
                    );
                    exchange.sendResponseHeaders(200, 0);

                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(
                                responseBody.getBytes(StandardCharsets.UTF_8)
                        );
                    }
                } finally {
                    exchange.close();
                }
            });

            fakeOllama.start();

            String baseUrl =
                    "http://127.0.0.1:" + fakeOllama.getAddress().getPort();

            OllamaTextGenerationClient client =
                    new OllamaTextGenerationClient(
                            new OllamaProperties(baseUrl, "test-model"),
                            JsonMapper.builder().build()
                    );

            ModelGenerationInput request = new ModelGenerationInput(
                    List.of(new ModelMessage("user", "测试输入")),
                    4096,
                    512
            );

            return client.streamMessage(request, onChunk);
        } finally {
            fakeOllama.stop(0);
        }
    }
}