package com.hzagent.application.memory;

public class MemoryConflictException extends RuntimeException {
    public MemoryConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
