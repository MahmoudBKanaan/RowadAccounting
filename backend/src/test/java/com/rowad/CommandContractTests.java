package com.rowad;

import com.rowad.shared.commands.CanonicalRequestHasher;
import com.rowad.shared.commands.CommandResult;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandContractTests {
    private final CanonicalRequestHasher hasher = new CanonicalRequestHasher(JsonMapper.builder().build());

    @Test
    void reorderedFieldsAndEquivalentDecimalShapesHashIdentically() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("lines", List.of(Map.of("quantity", new BigDecimal("2.000"), "name", "طباعة")));
        first.put("discount", 10);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("discount", new BigDecimal("10.0"));
        second.put("lines", List.of(Map.of("name", "طباعة", "quantity", 2)));
        assertEquals(hasher.sha256(first), hasher.sha256(second));
        assertNotEquals(hasher.sha256(first), hasher.sha256(Map.of("discount", 11,
                "lines", List.of(Map.of("name", "طباعة", "quantity", 2)))));
        assertEquals(64, hasher.sha256(first).length());
        assertThrows(IllegalArgumentException.class, () -> hasher.sha256(Map.of("bad", 0.1d)));
    }

    @Test
    void onlySuccessfulResourceResultsCanBeRecorded() {
        UUID id = UUID.randomUUID();
        assertEquals(id, new CommandResult(201, id, "/api/v1/orders/" + id, "{}").resourceId());
        assertThrows(IllegalArgumentException.class, () -> new CommandResult(500, id, null, "{}"));
        assertThrows(IllegalArgumentException.class, () -> new CommandResult(200, null, null, "{}"));
    }
}
