package com.rowad.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Versioned local-only HTML shell. Saved HTML embeds all style, font and logo bytes. */
final class DocumentTemplateV1 {
    static final String INVOICE_VERSION = "invoice-v1";
    static final String RECEIPT_VERSION = "receipt-v1";
    static final String FONT_VERSION = "almarai-v1";
    private static final String ROOT = "/documents/templates/v1/";
    private static final String CSS = new String(resource("print.css"), StandardCharsets.UTF_8);
    private static final byte[] REGULAR = resource("Almarai-Regular.ttf");
    private static final byte[] BOLD = resource("Almarai-Bold.ttf");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm")
            .withZone(ZoneId.of("Asia/Riyadh"));

    private DocumentTemplateV1() {}

    static String fontRegularSha256() { return sha256(REGULAR); }
    static String fontBoldSha256() { return sha256(BOLD); }

    static String open(String title) {
        return open(title, CSS);
    }

    static String open(String title, String css) {
        return "<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>"
                + "<meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" "
                + "content=\"default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'\">"
                + "<title>" + escape(title) + "</title><style>"
                + "@font-face{font-family:Almarai;src:url(data:font/ttf;base64,"
                + Base64.getEncoder().encodeToString(REGULAR) + ") format('truetype');font-weight:400}"
                + "@font-face{font-family:Almarai;src:url(data:font/ttf;base64,"
                + Base64.getEncoder().encodeToString(BOLD) + ") format('truetype');font-weight:700}"
                + css + "</style></head><body>";
    }

    static String close() { return "</body></html>"; }

    static String logo(LogoSnapshotInput logo) {
        return logo == null ? "" : "<img alt=\"شعار الشركة\" src=\"data:image/png;base64,"
                + Base64.getEncoder().encodeToString(logo.png()) + "\">";
    }

    static String escape(String raw) {
        if (raw == null) return "";
        return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;")
                .replace("\r\n", "\n").replace("\r", "\n").replace("\n", "<br>");
    }

    static String ltr(String raw) { return "<bdi class=\"ltr\">" + escape(raw) + "</bdi>"; }
    static String date(Instant instant) { return ltr(DATE.format(instant)); }
    static String money(String value) { return ltr(value) + " ر.س"; }

    private static byte[] resource(String name) {
        try (var stream = DocumentTemplateV1.class.getResourceAsStream(ROOT + name)) {
            if (stream == null) throw new IllegalStateException("Missing retained document asset: " + name);
            return stream.readAllBytes();
        } catch (IOException failure) { throw new IllegalStateException("Document asset read failed", failure); }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
