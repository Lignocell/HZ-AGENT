package com.hzagent.api;

import com.hzagent.application.ChatModelException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ChatExceptionHandler {
    @ExceptionHandler(ChatModelException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String,String>handleChatModelException(ChatModelException exception){
        return Map.of("error",exception.getMessage());
    }
}
