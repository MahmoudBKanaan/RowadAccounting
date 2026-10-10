package com.rowad.notifications;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Keep bounded SSE delivery independent of blocking document/report jobs. */
@Configuration(proxyBeanMethods = false)
public class EventSchedulingConfiguration {
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("rowad-jobs-");
    }

    @Bean
    ThreadPoolTaskScheduler eventStreamScheduler() {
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
