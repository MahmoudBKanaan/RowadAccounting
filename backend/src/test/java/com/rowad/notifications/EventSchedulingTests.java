package com.rowad.notifications;

import com.rowad.operations.BackgroundSchedulingConfiguration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class EventSchedulingTests {
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingEnabled {}

    @Test
    void dispatchAndStreamPollingContinueWhileBackgroundRenderingIsBlocked() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<CountDownLatch> dispatchTick = new AtomicReference<>();
        AtomicReference<CountDownLatch> streamTick = new AtomicReference<>();
        EventDispatcher dispatcher = mock(EventDispatcher.class);
        doAnswer(call -> {
            CountDownLatch tick = dispatchTick.get();
            if (tick != null) tick.countDown();
            return 0;
        }).when(dispatcher).dispatchBatch(any());
        EventStreamController streams = mock(EventStreamController.class);
        doAnswer(call -> {
            CountDownLatch tick = streamTick.get();
            if (tick != null) tick.countDown();
            return null;
        }).when(streams).push();

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "fast-event-polls", Map.of("rowad.events.poll-ms", "20",
                            "rowad.events.stream-poll-ms", "20")));
            context.register(BackgroundSchedulingConfiguration.class, SchedulingEnabled.class);
            context.registerBean(EventDeliveryGateway.class, () -> event -> {});
            context.registerBean(EventDispatchWorker.class, () -> new EventDispatchWorker(
                    dispatcher, context.getBeanProvider(EventDeliveryGateway.class)));
            context.registerBean(EventStreamController.class, () -> streams);
            context.refresh();
            try {
                context.getBean("taskScheduler", ThreadPoolTaskScheduler.class).schedule(() -> {
                    blocked.countDown();
                    try { release.await(); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                }, Instant.now());
                assertTrue(blocked.await(3, TimeUnit.SECONDS), "Background worker did not start");
                CountDownLatch dispatched = new CountDownLatch(1);
                CountDownLatch streamed = new CountDownLatch(1);
                dispatchTick.set(dispatched);
                streamTick.set(streamed);
                assertTrue(dispatched.await(3, TimeUnit.SECONDS),
                        "Event dispatch stalled behind background rendering");
                assertTrue(streamed.await(3, TimeUnit.SECONDS),
                        "Live stream polling stalled behind background rendering");
            } finally {
                release.countDown();
            }
        }
    }
}
