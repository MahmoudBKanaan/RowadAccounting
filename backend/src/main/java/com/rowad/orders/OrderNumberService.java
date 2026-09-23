package com.rowad.orders;

import com.rowad.operations.BusinessNumberAllocator;
import org.springframework.stereotype.Service;

@Service
public final class OrderNumberService {
    private final BusinessNumberAllocator allocator;

    public OrderNumberService(BusinessNumberAllocator allocator) {
        this.allocator = allocator;
    }

    /** Call only inside the future order-create command, never for preview/read. */
    public long allocateForNewOrder() {
        return allocator.allocate(BusinessNumberAllocator.Kind.ORDER);
    }

    /** Format the persisted value for a response after the create transaction commits. */
    public OrderNumber committedNumber(long persistedValue) {
        return new OrderNumber(persistedValue);
    }
}
