package com.hzagent.application.model;

import java.util.function.Consumer;

public interface TextGenerationClient {

    ModelGenerationResult sendMessage(ModelGenerationInput request);

    default ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk) {
        return streamMessage(request, onChunk, new GenerationCancellation());
    }

    //增加一个包含cancellation参数的构造方法
    ModelGenerationResult streamMessage(ModelGenerationInput request, Consumer<String> onChunk, GenerationCancellation cancellation);
}
