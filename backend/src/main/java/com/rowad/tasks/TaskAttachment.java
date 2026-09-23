package com.rowad.tasks;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "task_attachment")
public class TaskAttachment {
    @EmbeddedId private Key key;
    @Column(name = "attached_by", nullable = false) private UUID attachedBy;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 6) private AttachmentKind kind;
    @Column(nullable = false) private short position;
    @Column(name = "attached_at", nullable = false) private Instant attachedAt;

    protected TaskAttachment() {}

    public Key getKey() { return key; }
    public AttachmentKind getKind() { return kind; }

    @Embeddable
    public static class Key implements Serializable {
        @Column(name = "task_id", nullable = false) private UUID taskId;
        @Column(name = "file_id", nullable = false) private UUID fileId;

        protected Key() {}

        public UUID getTaskId() { return taskId; }
        public UUID getFileId() { return fileId; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key key)) return false;
            return Objects.equals(taskId, key.taskId) && Objects.equals(fileId, key.fileId);
        }

        @Override public int hashCode() { return Objects.hash(taskId, fileId); }
    }
}
