package com.rowad.tasks.files;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** References a blob only after FileStore has completed and validated its final move. */
@Repository
public class FileObjectRepository {
    private final JdbcTemplate jdbc;

    public FileObjectRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record FileObject(UUID id, UUID storageKey, String originalName, long byteSize,
            String mimeClassification, String sha256, UUID uploaderId, Instant verifiedAt) {
        FileStore.Blob blob() {
            return new FileStore.Blob(storageKey, originalName, byteSize,
                    mimeClassification, sha256);
        }
    }

    public void insert(UUID id, FileStore.Blob blob, UUID uploaderId, Instant verifiedAt) {
        insert(id, blob, uploaderId, verifiedAt, verifiedAt);
    }

    public void insert(UUID id, FileStore.Blob blob, UUID uploaderId, Instant verifiedAt,
            Instant uploadedAt) {
        Timestamp time = Timestamp.from(verifiedAt);
        jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                + "mime_classification,sha256,uploader_id,created_at,verified_at,uploaded_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?)", id, blob.storageKey(), blob.originalName(),
                blob.byteSize(), blob.mimeClassification(), blob.sha256(), uploaderId,
                time, time, Timestamp.from(uploadedAt));
    }

    public FileObject find(UUID id, UUID uploaderId) {
        List<FileObject> found = jdbc.query("SELECT id,storage_key,original_name,byte_size,"
                + "mime_classification,sha256,uploader_id,verified_at FROM file_object "
                + "WHERE id=? AND uploader_id=?", (rs, index) -> new FileObject(
                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6),
                        rs.getObject(7, UUID.class), rs.getTimestamp(8).toInstant()),
                id, uploaderId);
        return found.isEmpty() ? null : found.getFirst();
    }
}
