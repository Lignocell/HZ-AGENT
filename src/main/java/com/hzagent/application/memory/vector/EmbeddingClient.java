package com.hzagent.application.memory.vector;

public interface EmbeddingClient {
    //存记忆时调用
    float[] embedDocument(String text);
    //聊天检索时
    float[] embedQuery(String text);

    String modelVersion();

    int dimension();

}
