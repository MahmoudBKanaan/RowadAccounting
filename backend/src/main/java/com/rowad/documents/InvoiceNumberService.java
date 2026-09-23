package com.rowad.documents;

import com.rowad.operations.BusinessNumberAllocator;
import org.springframework.stereotype.Service;

@Service
public final class InvoiceNumberService {
    private final BusinessNumberAllocator allocator;

    public InvoiceNumberService(BusinessNumberAllocator allocator) {
        this.allocator = allocator;
    }

    public long allocateForNewInvoice() {
        return allocator.allocate(BusinessNumberAllocator.Kind.INVOICE);
    }
}
