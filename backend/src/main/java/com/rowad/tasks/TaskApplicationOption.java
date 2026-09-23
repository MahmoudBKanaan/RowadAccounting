package com.rowad.tasks;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "task_application_option")
public class TaskApplicationOption {
    @EmbeddedId private Key key;
    @Column(name = "label_snapshot", nullable = false, length = 200)
    private String labelSnapshot;

    protected TaskApplicationOption() {}

    public Key getKey() { return key; }
    public String getLabelSnapshot() { return labelSnapshot; }

    @Embeddable
    public static class Key implements Serializable {
        @Column(name = "task_id", nullable = false) private UUID taskId;
        @Column(name = "option_code", nullable = false, length = 32) private String optionCode;

        protected Key() {}

        public UUID getTaskId() { return taskId; }
        public String getOptionCode() { return optionCode; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key key)) return false;
            return Objects.equals(taskId, key.taskId) && Objects.equals(optionCode, key.optionCode);
        }

        @Override public int hashCode() { return Objects.hash(taskId, optionCode); }
    }
}
