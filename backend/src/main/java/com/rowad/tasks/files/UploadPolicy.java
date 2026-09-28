package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Immutable startup policy for opaque task-file intake; no native preview or extraction. */
@Component
public final class UploadPolicy {
    public static final long MAX_FILE_BYTES = 20_000_000L;
    public static final long MAX_MULTIPART_REQUEST_BYTES = 21_000_000L;
    public static final int MAX_TASK_ATTACHMENTS = 10;
    public static final int MAX_ACTIVE_STREAMS = 2;
    private static final Set<String> HARD_DENIED = Set.of(
            "exe", "dll", "bat", "cmd", "ps1", "vbs", "js", "jsx", "jsxbin", "msi");
    private static final int HEADER_LIMIT = 8192;

    private final Set<String> allowed;
    private final Set<String> denied;
    private final boolean linkedAssetZipEnabled;
    private final Semaphore streams = new Semaphore(MAX_ACTIVE_STREAMS, true);

    public UploadPolicy(@Value("${rowad.upload.policy-file:}") String localFile) {
        Properties properties = new Properties();
        try (InputStream source = UploadPolicy.class.getResourceAsStream("/upload-policy.properties")) {
            if (source == null) throw new IllegalStateException("Bundled upload policy is missing");
            properties.load(source);
            if (localFile != null && !localFile.isBlank()) {
                Path path = Path.of(localFile);
                if (!path.isAbsolute() || !Files.isRegularFile(path)) {
                    throw new IllegalStateException("Upload policy must be an existing absolute file");
                }
                try (InputStream override = Files.newInputStream(path)) {
                    properties.load(override);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Upload policy cannot be read", ex);
        }
        allowed = extensions(properties.getProperty("allowed-extensions"));
        denied = new HashSet<>(extensions(properties.getProperty("denied-extensions")));
        denied.addAll(HARD_DENIED);
        String zip = properties.getProperty("linked-asset-zip-enabled", "false").trim();
        if (!zip.equals("true") && !zip.equals("false")) {
            throw new IllegalStateException("linked-asset-zip-enabled must be true or false");
        }
        linkedAssetZipEnabled = Boolean.parseBoolean(zip);
        if (allowed.isEmpty()) throw new IllegalStateException("Upload allowlist is empty");
        if (!java.util.Collections.disjoint(allowed, denied) || allowed.contains("zip")) {
            throw new IllegalStateException("Upload allowlist contains a denied or archive extension");
        }
    }

    public boolean linkedAssetZipEnabled() { return linkedAssetZipEnabled; }
    public Set<String> allowedExtensions() { return allowed; }
    public Set<String> deniedExtensions() { return Set.copyOf(denied); }

    public void requireSingleFile(int filePartCount) {
        if (filePartCount != 1) throw BusinessRuleException.invalidInput("UPLOAD_ONE_FILE",
                "يجب رفع ملف واحد فقط في كل طلب.");
    }

    public void requireAttachmentCapacity(int existingCount, int addingCount) {
        if (existingCount < 0 || addingCount < 0
                || existingCount + addingCount > MAX_TASK_ATTACHMENTS) {
            throw BusinessRuleException.invalidInput("TASK_ATTACHMENT_LIMIT",
                    "الحد الأقصى للمهمة عشرة ملفات.");
        }
    }

    public void requireFileSize(long bytes) {
        if (bytes < 0 || bytes > MAX_FILE_BYTES) throw BusinessRuleException.tooLarge(
                "FILE_TOO_LARGE", "حجم الملف يتجاوز ٢٠ ميجابايت (٢٠٬٠٠٠٬٠٠٠ بايت).");
    }

    public void requireRequestSize(long bytes) {
        if (bytes < 0 || bytes > MAX_MULTIPART_REQUEST_BYTES) {
            throw BusinessRuleException.tooLarge("UPLOAD_REQUEST_TOO_LARGE",
                    "حجم طلب الرفع يتجاوز الحد المسموح.");
        }
    }

    /** Streams to staging with a bounded buffer and rejects byte 20,000,001. */
    public long copyBounded(InputStream source, OutputStream staging) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long copied = 0;
        int read;
        while ((read = source.read(buffer)) != -1) {
            copied += read;
            requireFileSize(copied);
            staging.write(buffer, 0, read);
        }
        if (copied == 0) throw BusinessRuleException.invalidInput("UPLOAD_EMPTY",
                "لا يمكن رفع ملف فارغ.");
        return copied;
    }

    /** Validates a bounded prefix; the later stream copier must recheck actual byte count. */
    public String requireSupported(String originalName, byte[] prefix) {
        if (originalName == null || originalName.isBlank() || originalName.length() > 255
                || originalName.indexOf('\0') >= 0 || originalName.contains("/")
                || originalName.contains("\\") || originalName.equals(".")
                || originalName.equals("..") || originalName.matches("^[A-Za-z]:.*")) {
            throw BusinessRuleException.invalidInput("UPLOAD_FILENAME",
                    "اسم الملف غير صالح.");
        }
        int dot = originalName.lastIndexOf('.');
        if (dot <= 0 || dot == originalName.length() - 1) return unsupported();
        String extension = originalName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (denied.contains(extension) || (!allowed.contains(extension)
                && !(extension.equals("zip") && linkedAssetZipEnabled))) return unsupported();
        if (prefix == null || prefix.length == 0 || prefix.length > HEADER_LIMIT) return unsupported();
        if (looksExecutable(prefix)) return unsupported();
        if (extension.equals("zip") && !starts(prefix, new byte[] {'P','K',3,4})
                && !starts(prefix, new byte[] {'P','K',5,6})) return unsupported();
        return extension;
    }

    public Lease beginStream() {
        if (!streams.tryAcquire()) throw BusinessRuleException.throttled("UPLOAD_BUSY",
                "جميع قنوات الرفع مشغولة. حاول مجدداً بعد قليل.");
        return new Lease();
    }

    public final class Lease implements AutoCloseable {
        private boolean closed;
        private Lease() {}
        @Override public synchronized void close() {
            if (!closed) { closed = true; streams.release(); }
        }
    }

    private static Set<String> extensions(String list) {
        if (list == null) throw new IllegalStateException("Upload extension list is missing");
        Set<String> result = new HashSet<>();
        for (String value : list.split(",")) {
            String extension = value.trim().toLowerCase(Locale.ROOT);
            if (!extension.matches("[a-z0-9]{1,16}")) {
                throw new IllegalStateException("Invalid upload extension configuration");
            }
            result.add(extension);
        }
        return Set.copyOf(result);
    }

    private static boolean looksExecutable(byte[] bytes) {
        if (starts(bytes, new byte[] {'M','Z'})
                || starts(bytes, new byte[] {0x7f,'E','L','F'})
                || starts(bytes, new byte[] {(byte)0xfe,(byte)0xed,(byte)0xfa,(byte)0xce})
                || starts(bytes, new byte[] {(byte)0xcf,(byte)0xfa,(byte)0xed,(byte)0xfe})
                || starts(bytes, new byte[] {'#','!'})) return true;
        String text = new String(bytes, StandardCharsets.ISO_8859_1)
                .stripLeading().toLowerCase(Locale.ROOT);
        return text.startsWith("<script") || text.startsWith("@echo off")
                || text.startsWith("powershell") || text.startsWith("<?php")
                || text.startsWith("<html") || text.startsWith("<!doctype html")
                || text.startsWith("<svg") && (text.contains("<script")
                        || text.matches("(?s).*\\son[a-z]+\\s*=.*"));
    }

    private static boolean starts(byte[] input, byte[] prefix) {
        return input.length >= prefix.length
                && Arrays.equals(input, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static String unsupported() {
        throw BusinessRuleException.unsupportedFormat("UNSUPPORTED_DESIGN_FILE",
                "صيغة الملف أو محتواه غير مدعوم.");
    }
}
