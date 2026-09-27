package com.rowad.tasks.files;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaskItemFilenameTests {
    private final FilenamePolicy policy = new FilenamePolicy();

    @Test void usesSavedItemNameAndOnlyAvailableDimensionsInWidthLengthOrder() {
        assertEquals("لوحة-25-120.pdf", TaskItemFilename.forItem("لوحة",
                new BigDecimal("25.000"), new BigDecimal("120.00"), "design.PDF"));
        assertEquals("لوحة-25.ai", TaskItemFilename.forItem("لوحة",
                new BigDecimal("25.0"), null, "design.ai"));
        assertEquals("لوحة-120.png", TaskItemFilename.forItem("لوحة",
                null, new BigDecimal("120.0"), "design.png"));
        assertEquals("لوحة.svg", TaskItemFilename.forItem("لوحة", null, null, "design.svg"));
    }

    @Test void sanitizesCatalogTextAndFitsUtf8FilenameLimitWithoutChangingExtension() {
        assertEquals("لوحة-تصميم-خاص-20.pdf", TaskItemFilename.forItem(
                "لوحة/تصميم:خاص", new BigDecimal("20"), null, "original.pdf"));
        assertEquals("item-CON.ai", TaskItemFilename.forItem("CON", null, null, "x.ai"));
        String leadingDot = TaskItemFilename.forItem("." + "واجهة".repeat(100),
                null, null, "x.pdf");
        assertTrue(leadingDot.startsWith("item-."));
        assertTrue(leadingDot.getBytes(StandardCharsets.UTF_8).length <= 255);
        String longName = TaskItemFilename.forItem("واجهة".repeat(100),
                new BigDecimal("12.5"), new BigDecimal("130"), "x.PDF");
        assertTrue(longName.getBytes(StandardCharsets.UTF_8).length <= 255);
        assertTrue(longName.endsWith("-12.5-130.pdf"));
        assertEquals(longName, policy.requireSafe(longName).displayName());
    }
}
