package com.rowad.orders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

class OrderLineConfigurationJsonTests {
    @Test
    void strictApiMapperReadsConfiguredPreview() {
        var mapper = JsonMapper.builder().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
        String json = """
                {"pricingMode":"CATALOG","discountPercent":0,"items":[
                  {"catalogItemId":"%s","catalogVersion":0,"quantity":"12.000",
                   "configuration":{"itemCount":2,"lengthCm":"200.000",
                     "widthCm":"300.000","selectedOptionIds":[],
                     "discountPercent":5,"manualUnitGross":null}}
                ]}
                """.formatted(UUID.randomUUID());
        var request = mapper.readValue(json, OrderPreviewRequest.class);
        assertEquals("200.000", request.items().getFirst().configuration()
                .lengthCm().asJson());
    }
}
