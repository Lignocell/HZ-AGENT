package com.hzagent.application.model;

import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;

@Component
public class ModelGenerationGate {
    private final Semaphore semaphore = new Semaphore(1);

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public boolean generateGate() {
        return semaphore.tryAcquire();
    }

    public void releaseGate() {
        semaphore.release();
    }
}
