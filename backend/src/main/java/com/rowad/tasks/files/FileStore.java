package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.Channels;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.io.OutputStream;
import java.io.FilterInputStream;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Same-root staging/final storage. Final keys are never derived from user filenames. */
@Component
public final class FileStore {
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;
    private final Path staging;
    private final Path finalized;
    private final UploadPolicy policy;
    private final FilenamePolicy filenames;

    public FileStore(@Value("${rowad.upload.root:}") String root,
            @Value("${rowad.upload.multipart-temp-root:}") String multipartRoot,
            UploadPolicy policy,
            FilenamePolicy filenames) {
        if (root == null || root.isBlank() || !Path.of(root).isAbsolute()) {
            throw new IllegalStateException("ROWAD_UPLOAD_ROOT must be an absolute local directory");
        }
        Path storage = Path.of(root).toAbsolutePath().normalize();
        this.staging = storage.resolve("staging");
        this.finalized = storage.resolve("final");
        this.policy = policy;
        this.filenames = filenames;
        try {
            Files.createDirectories(staging);
            Files.createDirectories(finalized);
            for (Path path : new Path[] {storage, staging, finalized}) {
                if (Files.isSymbolicLink(path) || !Files.isDirectory(path, NO_LINKS)) {
                    throw new IllegalStateException("Upload root must contain real local directories");
                }
            }
            if (!Files.getFileStore(staging).equals(Files.getFileStore(finalized))) {
                throw new IllegalStateException("Staging and final files must share one filesystem");
            }
            if (multipartRoot != null && !multipartRoot.isBlank()) {
                Path multipart = Path.of(multipartRoot).toAbsolutePath().normalize();
                if (!multipart.startsWith(storage) || Files.isSymbolicLink(multipart)
                        || !Files.isDirectory(multipart, NO_LINKS)
                        || !Files.getFileStore(multipart).equals(Files.getFileStore(staging))) {
                    throw new IllegalStateException("Multipart temporary files must share upload storage");
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Upload storage is unavailable", ex);
        }
    }

    public record Blob(UUID storageKey, String originalName, long byteSize,
            String mimeClassification, String sha256) {}

    Path stagingPath(UUID key) { return staging.resolve(key + ".part"); }

    Path finalPath(UUID key) { return finalized.resolve(key.toString()).resolve("blob"); }

    /** Delete only an application-generated staging UUID path; never traverse user input. */
    void deleteStaging(UUID key) throws IOException {
        if (key == null || !Files.isDirectory(staging, NO_LINKS)
                || Files.isSymbolicLink(staging)) throw new IOException("Unsafe staging root");
        Path target = stagingPath(key);
        if (!Files.exists(target, NO_LINKS)) return;
        if (!Files.isRegularFile(target, NO_LINKS) || Files.isSymbolicLink(target)) {
            throw new IOException("Unexpected staging entry");
        }
        Files.delete(target);
    }

    /** Delete one known final UUID/blob pair; refuse symlinks and unexpected siblings. */
    void deleteFinal(UUID key) throws IOException {
        if (key == null || !Files.isDirectory(finalized, NO_LINKS)
                || Files.isSymbolicLink(finalized)) throw new IOException("Unsafe final root");
        Path directory = finalPath(key).getParent();
        if (!Files.exists(directory, NO_LINKS)) return;
        if (!Files.isDirectory(directory, NO_LINKS) || Files.isSymbolicLink(directory)) {
            throw new IOException("Unexpected final directory");
        }
        Path blob = directory.resolve("blob");
        try (var entries = Files.list(directory)) {
            if (entries.anyMatch(path -> !path.getFileName().toString().equals("blob"))) {
                throw new IOException("Unexpected final directory contents");
            }
        }
        if (Files.exists(blob, NO_LINKS)) {
            if (!Files.isRegularFile(blob, NO_LINKS) || Files.isSymbolicLink(blob)) {
                throw new IOException("Unexpected final blob");
            }
            Files.delete(blob);
        }
        Files.delete(directory);
    }

    public Blob finalizeStaged(UUID stagingKey, UUID finalKey, String originalName,
            long expectedSize, String expectedMime, String expectedSha256) {
        FilenamePolicy.SafeName safeName = filenames.requireSafe(originalName);
        policy.requireFileSize(expectedSize);
        if (expectedSize == 0 || expectedMime == null || expectedMime.isBlank()
                || expectedSha256 == null || !expectedSha256.matches("[0-9a-f]{64}")) throw changed();
        Path source = stagingPath(stagingKey);
        Path destination = finalPath(finalKey);
        Path directory = destination.getParent();
        try {
            if (Files.exists(source, NO_LINKS)) {
                if (!Files.isRegularFile(source, NO_LINKS) || Files.exists(destination, NO_LINKS)) {
                    throw changed();
                }
                Inspection before = inspect(source, safeName, expectedSize, expectedSha256);
                try (FileChannel channel = FileChannel.open(source, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                prepareEmptyFinalDirectory(directory);
                try {
                    // An unsupported atomic move is a hard failure; never copy a partial final blob.
                    Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    throw BusinessRuleException.unavailable("UPLOAD_ATOMIC_MOVE_UNAVAILABLE",
                            "تعذر نقل الملف بأمان على وحدة التخزين هذه.");
                }
                Inspection after = inspect(destination, safeName, expectedSize, expectedSha256);
                if (!before.sha256().equals(after.sha256())) throw changed();
                return new Blob(finalKey, safeName.displayName(), after.byteSize(),
                        expectedMime, after.sha256());
            }
            // After a crash between atomic move and DB commit, the retained final key
            // allows a retry to validate that orphan and commit the reference safely.
            if (!Files.isDirectory(directory, NO_LINKS)
                    || !Files.isRegularFile(destination, NO_LINKS)) throw changed();
            Inspection existing = inspect(destination, safeName, expectedSize, expectedSha256);
            return new Blob(finalKey, safeName.displayName(), existing.byteSize(),
                    expectedMime, existing.sha256());
        } catch (IOException ex) {
            throw BusinessRuleException.unavailable("UPLOAD_STORAGE_UNAVAILABLE",
                    "تعذر إكمال حفظ الملف. حاول مرة أخرى.");
        }
    }

    public void verifyFinal(Blob blob) {
        Path path = finalPath(blob.storageKey());
        try {
            if (!Files.isDirectory(path.getParent(), NO_LINKS)
                    || !Files.isRegularFile(path, NO_LINKS)) throw changed();
            inspect(path, filenames.requireSafe(blob.originalName()),
                    blob.byteSize(), blob.sha256());
        } catch (IOException ex) {
            throw BusinessRuleException.unavailable("UPLOAD_STORAGE_UNAVAILABLE",
                    "تعذر قراءة الملف المحفوظ. حاول مرة أخرى.");
        }
    }

    /** MVC writes Resources on the request thread, avoiding concurrent JDBC session saves. */
    public Resource downloadResource(Blob blob) {
        return new AbstractResource() {
            @Override public String getDescription() { return "Verified attachment"; }
            @Override public long contentLength() { return blob.byteSize(); }
            @Override public InputStream getInputStream() throws IOException {
                Path path = finalPath(blob.storageKey());
                if (!Files.isDirectory(path.getParent(), NO_LINKS)
                        || Files.isSymbolicLink(path.getParent())
                        || !Files.isRegularFile(path, NO_LINKS)) throw changed();
                MessageDigest digest;
                try { digest = MessageDigest.getInstance("SHA-256"); }
                catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
                InputStream source = Files.newInputStream(path, StandardOpenOption.READ, NO_LINKS);
                return new FilterInputStream(source) {
                    private long received;
                    private boolean verified;
                    private void account(int count) throws IOException {
                        if (count < 0) {
                            if (!verified) {
                                verified = true;
                                if (received != blob.byteSize() || !HexFormat.of()
                                        .formatHex(digest.digest()).equals(blob.sha256()))
                                    throw new IOException("Attachment integrity check failed");
                            }
                        } else if ((received += count) > blob.byteSize()) {
                            throw new IOException("Attachment size changed");
                        }
                    }
                    @Override public int read() throws IOException {
                        int value = in.read();
                        if (value >= 0) digest.update((byte) value);
                        account(value < 0 ? -1 : 1);
                        return value;
                    }
                    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                        int count = in.read(buffer, offset, length);
                        if (count > 0) digest.update(buffer, offset, count);
                        account(count);
                        return count;
                    }
                };
            }
        };
    }

    /** Streams a verified immutable blob; no storage key or user filename becomes a web path. */
    public void copyFinal(Blob blob, OutputStream destination) {
        Path path = finalPath(blob.storageKey());
        try {
            if (!Files.isDirectory(path.getParent(), NO_LINKS)
                    || !Files.isRegularFile(path, NO_LINKS)) throw changed();
            try (FileChannel channel = FileChannel.open(path,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    InputStream source = Channels.newInputStream(channel)) {
                if (channel.size() != blob.byteSize()) throw changed();
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[64 * 1024];
                long sent = 0;
                int count;
                while ((count = source.read(buffer)) != -1) {
                    sent += count;
                    if (sent > blob.byteSize()) throw changed();
                    digest.update(buffer, 0, count);
                    destination.write(buffer, 0, count);
                }
                if (sent != blob.byteSize()
                        || !HexFormat.of().formatHex(digest.digest()).equals(blob.sha256())) {
                    throw changed();
                }
            }
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        } catch (IOException ex) {
            throw BusinessRuleException.unavailable("UPLOAD_STORAGE_UNAVAILABLE",
                    "تعذر قراءة الملف المحفوظ. حاول مرة أخرى.");
        }
    }

    private void prepareEmptyFinalDirectory(Path directory) throws IOException {
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException ex) {
            // A crash can leave the reserved directory without its blob.
            if (!Files.isDirectory(directory, NO_LINKS) || Files.isSymbolicLink(directory))
                throw changed();
            try (var entries = Files.list(directory)) {
                if (entries.findAny().isPresent()) throw changed();
            }
        }
    }

    private Inspection inspect(Path path, FilenamePolicy.SafeName name,
            long expectedSize, String expectedSha256) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
        long count = 0;
        byte[] prefix = new byte[8192];
        int prefixLength = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = Files.newInputStream(path, StandardOpenOption.READ)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                count += read;
                policy.requireFileSize(count);
                digest.update(buffer, 0, read);
                int part = Math.min(read, prefix.length - prefixLength);
                if (part > 0) {
                    System.arraycopy(buffer, 0, prefix, prefixLength, part);
                    prefixLength += part;
                }
            }
        }
        if (count == 0 || count != expectedSize) throw changed();
        byte[] header = Arrays.copyOf(prefix, prefixLength);
        policy.requireSupported(name.displayName(), header);
        String sha256 = HexFormat.of().formatHex(digest.digest());
        if (!sha256.equals(expectedSha256)) throw changed();
        return new Inspection(count, sha256);
    }

    private static BusinessRuleException changed() {
        return BusinessRuleException.conflict("UPLOAD_CHANGED",
                "تغير الملف المؤقت أو حالته. أعد رفعه وحاول مرة أخرى.");
    }

    private record Inspection(long byteSize, String sha256) {}
}
