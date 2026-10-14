package com.hzagent.application.model;

import java.util.function.Consumer;

public interface TextGenerationClient {

    ModelGenerationResult sendMessage(ModelGenerationInput request);

    void streamMessage(String message, Consumer<String> onChunk);  //函数式接口 ，
}
