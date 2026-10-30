package com.hzagent.application.chat;

/**
 * 上下文输入过长异常
 */
public class ContextInputTooLongException extends RuntimeException {
    public ContextInputTooLongException() {
        super("当前输入过长，加入系统设定后超出上下文预算，请缩短后重试");
    }
}
