package com.rowad.tasks;

import com.rowad.operations.BusinessNumberAllocator;
import org.springframework.stereotype.Service;

@Service
public final class TaskNumberService {
    private final BusinessNumberAllocator allocator;

    public TaskNumberService(BusinessNumberAllocator allocator) {
        this.allocator = allocator;
    }

    public long allocateForNewTask() {
        return allocator.allocate(BusinessNumberAllocator.Kind.TASK);
    }
}
