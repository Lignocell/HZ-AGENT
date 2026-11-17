package com.hzagent.application.memory;

public class MemoryConflictionException extends RuntimeException {
    public MemoryConflictionException(String message, Throwable cause) {
        super(message, cause);
    }
}
