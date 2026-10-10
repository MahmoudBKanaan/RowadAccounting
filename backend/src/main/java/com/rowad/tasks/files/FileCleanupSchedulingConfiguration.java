package com.rowad.tasks.files;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Lifetime deletion must continue while document and report jobs occupy their worker. */
@Configuration(proxyBeanMethods = false)
public class FileCleanupSchedulingConfiguration {
    @Bean
    ThreadPoolTaskScheduler fileCleanupScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("rowad-file-cleanup-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
