package com.hzagent.application.model;

public class ModelBusyException extends RuntimeException {
    public ModelBusyException(String message) {
        super(message);
    }
}
