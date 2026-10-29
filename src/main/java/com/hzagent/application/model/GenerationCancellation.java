package com.hzagent.application.model;

import java.util.Objects;

public class GenerationCancellation {
    //用户是否请求取消
    private boolean cancelled;
    //取消要执行的业务代码
    private Runnable cancelAction;
    //开始保存后，不再接收新的取消请求（AI生成完毕开始存库了，用户才点击停止）
    private boolean acceptingCancellation = true;
    //本次停止是否由超时触发
    private boolean timeOut;

    public boolean cancel() {
        return cancel(false);
    }

    public boolean timeout() {
        return cancel(true);
    }

    //取消是否是由超时引起的
    private boolean cancel(boolean causeByTimeout) {
        Runnable action;

        synchronized (this) {
            if (cancelled || !acceptingCancellation) {  //如果有取消请求，直接返回false
                return false;
            }
            cancelled = true;
            timeOut = causeByTimeout;
            action = cancelAction;
        }
        if (action != null) {
            action.run();
        }
        return true;
    }

    public synchronized boolean causeByTimeout() {
        return timeOut;
    }

    //把取消操作绑定到当前对象
    public void registerCancelAction(Runnable action) {
        Objects.requireNonNull(action, "取消操作不能为空");
        boolean cancelImmediately;
        synchronized (this) {
            cancelImmediately = cancelled;
            cancelAction = action;
        }
        //如果用户已经点击了取消
        if (cancelImmediately) {
            action.run();
        }
    }

    //执行完后取消登记
    public synchronized void unregisterCancelAction(Runnable action) {
        if (cancelAction == action) {
            cancelAction = null;
        }
    }

    //保证多线程安全
    public synchronized boolean isCancelled() {
        return cancelled;
    }

    //检查用户是否已经点击取消
    public void throwIfCancelled() {
        if (isCancelled()) {
            throw new GenerationCancelledException();
        }
    }

    //判断用户是否在ai生成完毕后才开始停止
    public synchronized boolean stopAcceptingCancellation() {
        acceptingCancellation = false;
        return cancelled;
    }
}
