package com.hzagent.infrastructure.ollama;

import org.springframework.boot.context.properties.ConfigurationProperties;


@ConfigurationProperties(prefix = "embedding")
public record EmbeddingProperties(
        String baseUrl,
        String model,
        String version,
        int dimension,
        long timeoutSeconds
) {
}
