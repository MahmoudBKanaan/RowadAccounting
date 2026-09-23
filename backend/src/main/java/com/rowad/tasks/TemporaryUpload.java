package com.rowad.tasks;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "temporary_upload")
public class TemporaryUpload {
    @Id private UUID id;
    @Column(nullable = false) private UUID token;
    @Column(name = "uploader_id", nullable = false) private UUID uploaderId;
    @Column(name = "storage_key", nullable = false) private UUID storageKey;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8) private UploadState state;
    @Column(name = "byte_size") private Long byteSize;
    @Column(name = "file_id") private UUID fileId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;

    protected TemporaryUpload() {}

    public UUID getId() { return id; }
    public UUID getToken() { return token; }
    public UploadState getState() { return state; }
    public UUID getFileId() { return fileId; }
}
