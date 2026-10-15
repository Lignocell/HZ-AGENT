package com.hzagent.application.model;

import java.util.function.Consumer;

public interface TextGenerationClient {

    ModelGenerationResult sendMessage(ModelGenerationInput request);

    ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk);  //函数式接口 ，
}
