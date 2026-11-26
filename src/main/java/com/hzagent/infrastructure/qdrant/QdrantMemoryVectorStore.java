package com.hzagent.infrastructure.qdrant;


import com.hzagent.application.memory.vector.EmbeddingClient;
import com.hzagent.application.memory.vector.MemorySearchHit;
import com.hzagent.application.memory.vector.MemoryVectorRecord;
import com.hzagent.application.memory.vector.MemoryVectorStore;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Collections;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.Filter;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.QueryPoints;
import io.qdrant.client.grpc.Points.ScoredPoint;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static io.qdrant.client.ConditionFactory.match;
import static io.qdrant.client.ConditionFactory.matchKeyword;
import static io.qdrant.client.PointIdFactory.id;
import static io.qdrant.client.QueryFactory.nearest;
import static io.qdrant.client.ValueFactory.value;
import static io.qdrant.client.VectorsFactory.vectors;
import static io.qdrant.client.WithPayloadSelectorFactory.enable;


@Component
public class QdrantMemoryVectorStore implements MemoryVectorStore, DisposableBean {
    private final QdrantClient client;
    private final QdrantProperties properties;
    private final EmbeddingClient embeddingClient;

    public QdrantMemoryVectorStore(EmbeddingClient embeddingClient, QdrantProperties properties) {
        if (properties.timeout() <= 0) {
            throw new IllegalArgumentException("Qdrant超时秒数必须大于0");
        }
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        //false表示本地开发不启用TLS加密
        this.client = new QdrantClient(QdrantGrpcClient.newBuilder(properties.host(), properties.port(), false).build());
    }

    @Override
    public void ensureCollection() {
        String collection = properties.collectionName();
        try {
            boolean exist = client.collectionExistsAsync(collection).get(properties.timeout(), TimeUnit.SECONDS);
            if (!exist) {
                //创建新集合
                client.createCollectionAsync(
                        collection,
                        VectorParams.newBuilder()
                                .setSize(embeddingClient.dimension())
                                .setDistance(Collections.Distance.Cosine)
                                .build()).get(properties.timeout(), TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("初始化 Qdrant collection 时线程被中断", exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("初始化 Qdrant collection 失败：" + collection, exception);
        }
    }

    @Override
    public void updateMemory(MemoryVectorRecord record) {
        if (record.vector() == null || record.vector().length != embeddingClient.dimension()) {
            throw new IllegalArgumentException("记忆向量维度不合法");
        }
        PointStruct point = PointStruct.newBuilder()
                .setId(id(record.memoryId()))
                .setVectors(vectors(record.vector()))
                .putAllPayload(Map.of(
                        "memoryId", value(record.memoryId()),
                        "userId", value(record.userId()),
                        "type", value(record.type()),
                        "version", value(record.version()),
                        "embeddingVersion", value(record.embeddingVersion())
                )).build();
        try {
            client.upsertAsync(properties.collectionName(), List.of(point)).get(properties.timeout(), TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("写入Qdrant记忆向量时线程中断", exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("写入Qdrant记忆向量失效，memoryId=" + record.memoryId(), exception);
        }
    }

    @Override
    public void deleteMemory(long memoryId) {
        try {
            client.deleteAsync(properties.collectionName(), List.of(id(memoryId))).get(properties.timeout(), TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("删除 Qdrant 记忆向量时线程被中断", exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("删除 Qdrant 记忆向量失败，memoryId=" + memoryId, exception);
        }

    }

    @Override
    public List<MemorySearchHit> searchMemory(long userId, float[] queryVector, String embeddingVersion, int limit,
                                              float scoreThreshold) {
        if (limit <= 0) {
            return List.of();
        }
        Filter filter = Filter.newBuilder()
                //addMust必须满足
                .addMust(match("userId", userId))
                .addMust(matchKeyword("embeddingVersion", embeddingVersion))
                .build();
        QueryPoints query = QueryPoints.newBuilder()
                //指定表名
                .setCollectionName(properties.collectionName())
                //筛选器
                .setFilter(filter)
                //按余弦相似度，找出离这串 queryVector 最近的记录
                .setQuery(nearest(queryVector))
                .setLimit(limit)
                //相似度数值低于scoreThreshold筛选剔除
                .setScoreThreshold(scoreThreshold)
                .setWithPayload(enable(true))
                .build();
        try {
            //将query发送给Qdrant
            List<ScoredPoint> points = client.queryAsync(query).get(properties.timeout(), TimeUnit.SECONDS);
            List<MemorySearchHit> hit = new ArrayList<>(points.size());
            for (ScoredPoint point : points) {
                Map<String, Value> payload = point.getPayloadMap();
                Value idValue = payload.get("memoryId");
                Value versionValue = payload.get("version");
                if (idValue == null || versionValue == null) {
                    continue;
                }
                hit.add(new MemorySearchHit(idValue.getIntegerValue(), versionValue.getIntegerValue(), point.getScore()));
            }
            return hit;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("检索 Qdrant 记忆向量时线程被中断", exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("检索 Qdrant 记忆向量失败", exception);
        }
    }

    @Override
    public void destroy() {
        client.close();
    }
}
