package com.rowad.operations;

import com.rowad.shared.api.OpenApiCatalog;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class OperationsOpenApiTests {
    @Test void publishedOperationalMeasurementsAllowUnknownCountsAndTimes() {
        var doc = new ObjectMapper().readTree(OpenApiCatalog.render());
        var schemas = doc.path("components").path("schemas");
        assertEquals("#/components/schemas/OperationalSignals", schemas.path("OperationsStatus")
                .path("properties").path("work").path("$ref").asString());
        assertEquals("#/components/schemas/CertificateStatus", schemas.path("OperationsStatus")
                .path("properties").path("certificate").path("$ref").asString());
        for (String[] field : new String[][]{{"OperationalJobs", "failed"}, {"OperationalJobs", "measuredAtUtc"},
                {"OperationalLogins", "failuresInActiveIpWindows"}, {"CertificateStatus", "serverNotAfterUtc"}}) {
            var variants = schemas.path(field[0]).path("properties").path(field[1]).path("anyOf");
            assertEquals(2, variants.size());
            assertEquals("null", variants.get(1).path("type").asString());
        }
        assertFalse(schemas.path("OperationalLogins").toString().contains("subject_hash"));
        assertFalse(schemas.path("OperationalJobs").toString().contains("worker_id"));
    }
}
