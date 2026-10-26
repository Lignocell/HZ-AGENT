package com.hzagent.application.model;

public class GenerationCancelledException extends ModelInvocationException {
    public GenerationCancelledException() {
        super("本次生成已取消");
    }
    //保留原始原因
    public GenerationCancelledException(Throwable cause) {
        super("本次生成已取消", cause);
    }
}
