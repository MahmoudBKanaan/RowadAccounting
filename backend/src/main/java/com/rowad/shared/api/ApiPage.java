package com.rowad.shared.api;

import java.util.List;

/** Zero-based pagination contract: default 25, maximum 100 (see PageQuery). */
public record ApiPage<T>(List<T> items, int page, int size, long totalElements) {
    public ApiPage {
        items = List.copyOf(items);
        if (page < 0 || size < 1 || size > 100 || totalElements < 0 || items.size() > size) {
            throw new IllegalArgumentException("Invalid page metadata");
        }
    }
}
