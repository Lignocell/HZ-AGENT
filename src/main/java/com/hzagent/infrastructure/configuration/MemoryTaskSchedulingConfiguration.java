package com.hzagent.infrastructure.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务使用线程
 */
@Configuration
@EnableScheduling
public class MemoryTaskSchedulingConfiguration {
    @Bean
    public ThreadPoolTaskScheduler memoryExtractionScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("memory-extraction-");
        return scheduler;
    }
    @Bean
    public ThreadPoolTaskScheduler memoryIndexScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("memory-index-");
        return scheduler;
    }
}
