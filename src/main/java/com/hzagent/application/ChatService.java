package com.hzagent.application;

import org.springframework.stereotype.Service;

@Service
public class ChatService {
    private final ChatModelClient chatModelClient;

    public ChatService(ChatModelClient chatModelClient) {
        this.chatModelClient = chatModelClient;
    }

    public String chat(String message) {
        return chatModelClient.sendMessage(message);
    }
}