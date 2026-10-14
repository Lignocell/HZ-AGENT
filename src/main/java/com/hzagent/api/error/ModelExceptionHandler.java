package com.hzagent.api.error;

import com.hzagent.application.model.ModelInvocationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ModelExceptionHandler {
    @ExceptionHandler(ModelInvocationException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String,String>handleChatModelException(ModelInvocationException exception){
        return Map.of("error",exception.getMessage());
    }
}
