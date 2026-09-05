package com.hzagent.application;

import org.springframework.stereotype.Service;

import java.util.function.Consumer;

@Service
public class ChatService {
    private final ChatModelClient chatModelClient;

    public ChatService(ChatModelClient chatModelClient) {
        this.chatModelClient = chatModelClient;
    }

    public String chat(String message) {
        return chatModelClient.sendMessage(message);
    }

    public void streamChat(String message,Consumer<String> onChunk) {
        chatModelClient.streamMessage(message,onChunk);
    }
}