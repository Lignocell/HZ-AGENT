package com.hzagent.infrastructure.qdrant;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 *
 * @param collectionName  向量集合的名字，类似于MySQL表名
 * @param timeout  超时时间s
 */
@ConfigurationProperties(prefix = "qdrant")
public record QdrantProperties(
        String host,
        int port,
        String collectionName,
        long timeout
) {
}
