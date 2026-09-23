package com.rowad.documents;

import com.rowad.operations.BusinessNumberAllocator;
import org.springframework.stereotype.Service;

@Service
public final class ReceiptNumberService {
    private final BusinessNumberAllocator allocator;

    public ReceiptNumberService(BusinessNumberAllocator allocator) {
        this.allocator = allocator;
    }

    public long allocateForNewReceipt() {
        return allocator.allocate(BusinessNumberAllocator.Kind.RECEIPT);
    }
}
