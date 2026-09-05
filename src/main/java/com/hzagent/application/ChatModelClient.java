package com.hzagent.application;

import java.util.function.Consumer;

public interface ChatModelClient {
    String sendMessage(String message);
    void streamMessage(String message, Consumer<String> onChunk);  //函数式接口 ，
}
