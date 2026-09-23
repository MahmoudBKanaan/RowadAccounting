package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import jakarta.annotation.PreDestroy;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import org.springframework.stereotype.Service;

/** One bounded worker; only re-encoded PNG/JPEG raster pixels may become inline content. */
@Service
public final class ThumbnailService {
    static final long MAX_DECODED_PIXELS = 20_000_000L;
    static final int MAX_EDGE = 512;
    static final int MAX_OUTPUT_BYTES = 2_000_000;
    static final long TIMEOUT_SECONDS = 5;

    private final FileStore files;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new SynchronousQueue<>(), job -> {
                Thread thread = new Thread(job, "rowad-thumbnail");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public ThumbnailService(FileStore files) { this.files = files; }

    public byte[] render(FileStore.Blob blob) {
        String sourceFormat = switch (blob.mimeClassification()) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpeg";
            default -> throw unavailable("PREVIEW_UNSUPPORTED",
                    "المعاينة غير متاحة لهذا النوع من الملفات؛ يمكنك تنزيله.");
        };
        Future<byte[]> result;
        try {
            result = worker.submit(() -> decode(blob, sourceFormat));
        } catch (RejectedExecutionException busy) {
            throw BusinessRuleException.throttled("PREVIEW_BUSY",
                    "تجهيز المعاينة مشغول. حاول لاحقاً أو نزّل الملف.");
        }
        try {
            return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException timedOut) {
            result.cancel(true);
            throw BusinessRuleException.unavailable("PREVIEW_TIMEOUT",
                    "استغرقت المعاينة وقتاً طويلاً؛ يمكنك تنزيل الملف.");
        } catch (InterruptedException interrupted) {
            result.cancel(true);
            Thread.currentThread().interrupt();
            throw BusinessRuleException.unavailable("PREVIEW_INTERRUPTED",
                    "تعذر تجهيز المعاينة الآن؛ يمكنك تنزيل الملف.");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof BusinessRuleException business) throw business;
            throw unavailable("PREVIEW_INVALID",
                    "تعذر تجهيز معاينة آمنة لهذا الملف؛ يمكنك تنزيله.");
        }
    }

    private byte[] decode(FileStore.Blob blob, String format) {
        files.verifyFinal(blob);
        Path path = files.finalPath(blob.storageKey());
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw unavailable("PREVIEW_INVALID", "تعذر قراءة الملف للمعاينة؛ يمكنك تنزيله.");
        }
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) throw unavailable("PREVIEW_UNAVAILABLE",
                "معالج الصور غير متاح؛ يمكنك تنزيل الملف.");
        ImageReader reader = readers.next();
        try (FileImageInputStream input = new FileImageInputStream(path.toFile())) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width < 1 || height < 1 || (long) width * height > MAX_DECODED_PIXELS) {
                throw unavailable("PREVIEW_TOO_LARGE",
                        "الصورة أكبر من حد المعاينة الآمن؛ يمكنك تنزيلها.");
            }
            ImageReadParam parameters = reader.getDefaultReadParam();
            int sample = Math.max(1, Math.max((width + MAX_EDGE - 1) / MAX_EDGE,
                    (height + MAX_EDGE - 1) / MAX_EDGE));
            parameters.setSourceSubsampling(sample, sample, 0, 0);
            BufferedImage decoded = reader.read(0, parameters);
            if (decoded == null || decoded.getWidth() < 1 || decoded.getHeight() < 1
                    || decoded.getWidth() > MAX_EDGE || decoded.getHeight() > MAX_EDGE) {
                throw unavailable("PREVIEW_INVALID",
                        "تعذر تجهيز معاينة آمنة لهذا الملف؛ يمكنك تنزيله.");
            }
            BufferedImage safe = new BufferedImage(decoded.getWidth(), decoded.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = safe.createGraphics();
            try { graphics.drawImage(decoded, 0, 0, null); }
            finally { graphics.dispose(); }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (LimitedOutput output = new LimitedOutput(bytes)) {
                if (!ImageIO.write(safe, "png", output)) {
                    throw unavailable("PREVIEW_UNAVAILABLE",
                            "معالج الصور غير متاح؛ يمكنك تنزيل الملف.");
                }
            }
            return bytes.toByteArray();
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof BusinessRuleException business) throw business;
            throw unavailable("PREVIEW_INVALID",
                    "تعذر تجهيز معاينة آمنة لهذا الملف؛ يمكنك تنزيله.");
        } finally {
            reader.dispose();
        }
    }

    private static BusinessRuleException unavailable(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }

    @PreDestroy public void stop() { worker.shutdownNow(); }

    private static final class LimitedOutput extends FilterOutputStream {
        private int count;
        LimitedOutput(ByteArrayOutputStream target) { super(target); }
        @Override public void write(int value) throws IOException {
            if (++count > MAX_OUTPUT_BYTES) throw new IOException("Thumbnail output limit");
            out.write(value);
        }
        @Override public void write(byte[] value, int start, int length) throws IOException {
            if (length > MAX_OUTPUT_BYTES - count) throw new IOException("Thumbnail output limit");
            out.write(value, start, length);
            count += length;
        }
    }
}
