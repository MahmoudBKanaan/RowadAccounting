package com.rowad.documents;

import com.rowad.catalog.SafeLogoPng;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** A checked copy of one approved, immutable raster asset at issue time. */
public record LogoSnapshotInput(UUID id, int version, String checksumSha256, byte[] png) {
    public LogoSnapshotInput {
        Objects.requireNonNull(id, "logo id");
        if (version < 1 || png == null || png.length == 0 || png.length > 2_000_000) {
            throw new IllegalArgumentException("Invalid document logo");
        }
        png = Arrays.copyOf(png, png.length);
        SafeLogoPng.verify(png);
        if (!sha256(png).equals(checksumSha256)) {
            throw new IllegalArgumentException("Document logo checksum mismatch");
        }
    }

    @Override public byte[] png() { return Arrays.copyOf(png, png.length); }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
