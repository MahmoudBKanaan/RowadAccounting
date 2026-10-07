package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SafeLogoPngTests {
    @Test void contentCredentialsRemainOpaqueAndDoNotChangePixels() throws Exception {
        byte[] original = png();
        byte[] withCredentials = addChunk(original, "caBX", new byte[] {1, 2, 3, 4});
        assertEquals(new SafeLogoPng.Dimensions(32, 32), SafeLogoPng.verify(withCredentials));
        var decoded = ImageIO.read(new java.io.ByteArrayInputStream(withCredentials));
        var baseline = ImageIO.read(new java.io.ByteArrayInputStream(original));
        assertArrayEquals(baseline.getRGB(0, 0, 32, 32, null, 0, 32),
                decoded.getRGB(0, 0, 32, 32, null, 0, 32));
    }

    @Test void metadataStillRequiresValidCrcAndBoundedPngStructure() throws Exception {
        byte[] image = addChunk(png(), "caBX", new byte[] {1, 2, 3, 4});
        byte[] invalidCrc = image.clone();
        invalidCrc[41] ^= 1;
        assertThrows(BusinessRuleException.class, () -> SafeLogoPng.verify(invalidCrc));
        assertThrows(BusinessRuleException.class,
                () -> SafeLogoPng.verify(Arrays.copyOf(image, image.length - 1)));
        assertThrows(BusinessRuleException.class,
                () -> SafeLogoPng.verify(Arrays.copyOf(image, image.length + 1)));
        assertThrows(BusinessRuleException.class,
                () -> SafeLogoPng.verify(new byte[SafeLogoPng.MAX_BYTES + 1]));
    }

    @Test void AnimationAndUnknownChunksRemainRejected() throws Exception {
        for (String type : new String[] {"acTL", "fcTL", "fdAT", "tEXt", "zzZZ"}) {
            byte[] image = addChunk(png(), type, new byte[] {1, 2, 3, 4});
            assertThrows(BusinessRuleException.class, () -> SafeLogoPng.verify(image), type);
        }
    }

    private static byte[] png() throws Exception {
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB),
                "png", output));
        return output.toByteArray();
    }

    private static byte[] addChunk(byte[] png, String type, byte[] data) throws Exception {
        var output = new ByteArrayOutputStream();
        output.write(png, 0, 33); // signature and IHDR
        var chunk = new DataOutputStream(output);
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        chunk.writeInt(data.length);
        chunk.write(name);
        chunk.write(data);
        var crc = new CRC32();
        crc.update(name);
        crc.update(data);
        chunk.writeInt((int) crc.getValue());
        output.write(png, 33, png.length - 33);
        return output.toByteArray();
    }
}
