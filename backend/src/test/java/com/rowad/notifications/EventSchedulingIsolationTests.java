package com.rowad.notifications;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

class EventSchedulingIsolationTests {
    @Test void blockedDefaultJobCannotStarveTheActualSseSchedulingLane() throws Exception {
        assertEquals("eventStreamScheduler", EventStreamController.class.getMethod("push")
                .getAnnotation(Scheduled.class).scheduler());
        try (var context = new AnnotationConfigApplicationContext(Fixture.class)) {
            Probe probe = context.getBean(Probe.class);
            try {
                assertTrue(probe.defaultEntered.await(3, TimeUnit.SECONDS));
                assertTrue(probe.eventWhileDefaultBlocked.await(2, TimeUnit.SECONDS),
                        "A blocked document/report lane must not postpone SSE/heartbeats");
                assertEquals(1, probe.releaseDefault.getCount());
            } finally {
                probe.releaseDefault.countDown();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @Import(EventSchedulingConfiguration.class)
    static class Fixture {
        @Bean Probe probe() { return new Probe(); }
    }

    static class Probe {
        final CountDownLatch defaultEntered = new CountDownLatch(1);
        final CountDownLatch releaseDefault = new CountDownLatch(1);
        final CountDownLatch eventWhileDefaultBlocked = new CountDownLatch(1);

        @Scheduled(fixedDelay = 20)
        public void blockingJob() throws InterruptedException {
            defaultEntered.countDown();
            releaseDefault.await(10, TimeUnit.SECONDS);
        }

        @Scheduled(fixedDelay = 20, scheduler = "eventStreamScheduler")
        public void eventTick() {
            if (defaultEntered.getCount() == 0 && releaseDefault.getCount() == 1) {
                eventWhileDefaultBlocked.countDown();
            }
        }
    }
}
