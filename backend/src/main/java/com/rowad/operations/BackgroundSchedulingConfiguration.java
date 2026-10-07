package com.rowad.operations;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Keep live delivery running while a document or report waits for Chromium. */
@Configuration(proxyBeanMethods = false)
public class BackgroundSchedulingConfiguration {
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("rowad-background-");
    }

    @Bean
    public ThreadPoolTaskScheduler eventTaskScheduler() {
        return scheduler("rowad-events-");
    }

    private static ThreadPoolTaskScheduler scheduler(String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
