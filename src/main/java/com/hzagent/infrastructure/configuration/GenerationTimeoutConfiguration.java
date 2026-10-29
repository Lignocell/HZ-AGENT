package com.hzagent.infrastructure.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

@Configuration
public class GenerationTimeoutConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    //ScheduledExecutorService安排任务在指定时间后执行
    public ScheduledExecutorService scheduledTimeoutService() {
        //创建计时工具
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(
                1, runnable -> new Thread(runnable, "generation-timeout"));
        scheduler.setRemoveOnCancelPolicy(true);  //清理已经结束但还没到达时间的记录
        return scheduler;
    }
}
