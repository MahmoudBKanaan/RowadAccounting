package com.rowad.tasks;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "file_object")
public class FileObject {
    @Id private UUID id;
    @Column(name = "storage_key", nullable = false) private UUID storageKey;
    @Column(name = "original_name", nullable = false, length = 255) private String originalName;
    @Column(name = "byte_size", nullable = false) private long byteSize;
    @Column(name = "mime_classification", nullable = false, length = 127)
    private String mimeClassification;
    @Column(nullable = false, length = 64) private String sha256;
    @Column(name = "uploader_id", nullable = false) private UUID uploaderId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "verified_at", nullable = false) private Instant verifiedAt;

    protected FileObject() {}

    public UUID getId() { return id; }
    public UUID getStorageKey() { return storageKey; }
    public UUID getUploaderId() { return uploaderId; }
    public Instant getVerifiedAt() { return verifiedAt; }
}
