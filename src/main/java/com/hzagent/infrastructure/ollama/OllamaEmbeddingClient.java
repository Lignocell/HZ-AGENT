package com.hzagent.infrastructure.ollama;

import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.model.ModelInvocationException;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
public class OllamaEmbeddingClient implements EmbeddingClient {
    private static final int MAX_INPUT_CHARS = 2000;
    //日志+前缀
    private static final String DOCUMENT_PREFIX = "title: none | text: ";
    private static final String QUERY_PREFIX = "task: search result | query: ";

    private final RestClient restClient;
    private final EmbeddingProperties properties;

    public OllamaEmbeddingClient(EmbeddingProperties properties) {
        if (properties.dimension() <= 0 || properties.timeoutSeconds() <= 0) {
            throw new IllegalArgumentException("Embedding 维度与超时时间必须大于 0");
        }
        //使用Duration避免传错单位
        Duration timeout = Duration.ofSeconds(properties.timeoutSeconds());
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        this.restClient = RestClient.builder().baseUrl(properties.baseUrl()).requestFactory(requestFactory).build();
        this.properties = properties;
    }

    @Override
    public float[] embedDocument(String text) {
        return embed(DOCUMENT_PREFIX + validateText(text));
    }

    @Override
    public float[] embedQuery(String text) {
        return embed(QUERY_PREFIX + validateText(text));
    }

    @Override
    public String modelVersion() {
        return properties.version();
    }

    @Override
    public int dimension() {
        return properties.dimension();
    }

    private String validateText(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("向量化文本不能为空");
        }
        //清洗空格
        String trimmed = text.strip();
        if (trimmed.length() > MAX_INPUT_CHARS) {
            throw new IllegalArgumentException("向量化文本不能超过" + MAX_INPUT_CHARS + "个字符");
        }
        return trimmed;
    }

    private float[] embed(String formattedInput) {
        try {
            //从JSON----Java
            OllamaEmbedResponse response = restClient.post().uri("/api/embed").contentType(MediaType.APPLICATION_JSON)
                    .body(new OllamaEmbedRequest(properties.model(), formattedInput)).retrieve().body(OllamaEmbedResponse.class);
            if (response == null || response.embeddings() == null || response.embeddings().isEmpty()) {
                throw new ModelInvocationException("Embedding服务未返回有效向量");
            }
            List<Double> turn = response.embeddings().get(0);
            if (turn == null || turn.size() != properties.dimension()) {
                int actual;
                if (turn == null) {
                    actual = 0;
                } else {
                    actual = turn.size();
                }
                throw new ModelInvocationException("Embedding 维度不匹配，期望 " + properties.dimension() + "，实际 "
                        + actual);
            }
            float[] turned = new float[turn.size()];
            for (int i = 0; i < turn.size(); i++) {
                turned[i] = turn.get(i).floatValue();
            }
            return turned;
        } catch (RestClientException e) {
            throw new ModelInvocationException("调用Embedding服务失败，模型" + properties.model(), e);
        }
    }

    private record OllamaEmbedRequest(String model, String input) {
    }

    private record OllamaEmbedResponse(String model, List<List<Double>> embeddings) {
    }
}
