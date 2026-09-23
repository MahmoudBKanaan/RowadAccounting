package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ThumbnailServiceBoundsTests {
    @Test void busyDecoderRejectsAnotherRequestAndTimesOutWithoutQueueing() throws Exception {
        FileStore files = mock(FileStore.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            while (release.getCount() != 0) {
                try { release.await(100, TimeUnit.MILLISECONDS); }
                catch (InterruptedException ignored) { /* simulate a non-interruptible decoder */ }
            }
            return null;
        }).when(files).verifyFinal(any());
        ThumbnailService thumbnails = new ThumbnailService(files);
        FileStore.Blob image = new FileStore.Blob(UUID.randomUUID(), "image.png", 100,
                "image/png", "0".repeat(64));
        try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = clients.submit(() -> assertThrows(BusinessRuleException.class,
                    () -> thumbnails.render(image)).code());
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals("PREVIEW_BUSY", assertThrows(BusinessRuleException.class,
                    () -> thumbnails.render(image)).code());
            assertEquals("PREVIEW_TIMEOUT", first.get(8, TimeUnit.SECONDS));
            assertEquals("PREVIEW_BUSY", assertThrows(BusinessRuleException.class,
                    () -> thumbnails.render(image)).code());
        } finally {
            release.countDown();
            thumbnails.stop();
        }
    }
}
