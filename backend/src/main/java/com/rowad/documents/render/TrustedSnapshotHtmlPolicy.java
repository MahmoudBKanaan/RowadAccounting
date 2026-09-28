package com.rowad.documents.render;

import com.rowad.documents.DocumentSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fail-closed intake for already-persisted, issue-time document HTML. */
public final class TrustedSnapshotHtmlPolicy {
    public static final int MAX_HTML_BYTES = 12_000_000;
    private static final Pattern ACTIVE_TAG = Pattern.compile(
            "<\\s*/?\\s*(?:script|iframe|frame|object|embed|link|base|form|input|button|"
            + "textarea|svg|video|audio|applet)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EVENT_ATTRIBUTE = Pattern.compile(
            "<[^>]*\\s+on[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERENCE_ATTRIBUTE = Pattern.compile(
            "\\b(src|href|srcset|poster|action|formaction|data)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_URL = Pattern.compile(
            "url\\(\\s*['\"]?([^)'\"]+)['\"]?\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_IMPORT = Pattern.compile("@import\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern STYLE_BLOCK = Pattern.compile("<style>(.*?)</style>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern STYLE_ATTRIBUTE = Pattern.compile("\\bstyle\\s*=",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_IMAGE = Pattern.compile("data:image/png;base64,[A-Za-z0-9+/=]+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_FONT = Pattern.compile("data:font/ttf;base64,[A-Za-z0-9+/=]+",
            Pattern.CASE_INSENSITIVE);

    private TrustedSnapshotHtmlPolicy() {}

    public static void validate(UUID documentId, DocumentSnapshot snapshot) {
        Objects.requireNonNull(documentId, "documentId");
        Objects.requireNonNull(snapshot, "snapshot");
        Map<String, Object> payload = snapshot.payload();
        String type = Objects.toString(payload.get("documentType"), "");
        String number = Objects.toString(payload.get("number"), "");
        boolean versionMatches = "INVOICE".equals(type)
                && ("invoice-v1".equals(snapshot.templateVersion())
                    || "invoice-v2".equals(snapshot.templateVersion()))
                && number.matches("I-[0-9]{8}")
                || "RECEIPT".equals(type)
                    && ("receipt-v1".equals(snapshot.templateVersion())
                        || "receipt-v2".equals(snapshot.templateVersion())
                        || "receipt-v3".equals(snapshot.templateVersion())
                        || "installment-receipt-v1".equals(snapshot.templateVersion())
                        || "tax-invoice-preview-v1".equals(snapshot.templateVersion())
                        || "tax-invoice-preview-v2".equals(snapshot.templateVersion())
                        || "tax-invoice-preview-v3".equals(snapshot.templateVersion()))
                && number.matches("R-[0-9]{8}");
        if (!versionMatches) throw new IllegalArgumentException("Unsupported document snapshot version");
        validateHtml(snapshot.html());
    }

    public static void validateHtml(String html) {
        if (html == null || html.getBytes(StandardCharsets.UTF_8).length > MAX_HTML_BYTES
                || !html.startsWith("<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>")
                || !html.contains("Content-Security-Policy")
                || !html.endsWith("</body></html>")
                || ACTIVE_TAG.matcher(html).find()
                || EVENT_ATTRIBUTE.matcher(html).find()) {
            throw new IllegalArgumentException("Untrusted document HTML");
        }
        Matcher tags = HTML_TAG.matcher(html);
        while (tags.find()) {
            String tag = tags.group();
            if (STYLE_ATTRIBUTE.matcher(tag).find()) {
                throw new IllegalArgumentException("Inline document style is not allowed");
            }
            Matcher attributes = REFERENCE_ATTRIBUTE.matcher(tag);
            while (attributes.find()) {
                String name = attributes.group(1).toLowerCase(java.util.Locale.ROOT);
                String value = Objects.toString(attributes.group(2),
                        Objects.toString(attributes.group(3), attributes.group(4)));
                if (!"src".equals(name) || !DATA_IMAGE.matcher(value).matches()) {
                    throw new IllegalArgumentException("Document contains a nonlocal reference");
                }
            }
        }
        Matcher styles = STYLE_BLOCK.matcher(html);
        int styleCount = 0;
        while (styles.find()) {
            styleCount++;
            String css = styles.group(1);
            if (CSS_IMPORT.matcher(css).find()) {
                throw new IllegalArgumentException("Document CSS imports are not allowed");
            }
            Matcher urls = CSS_URL.matcher(css);
            while (urls.find()) {
                if (!DATA_FONT.matcher(urls.group(1)).matches()) {
                    throw new IllegalArgumentException("Document CSS contains a nonlocal reference");
                }
            }
        }
        if (styleCount != 1) throw new IllegalArgumentException("Document style is missing or duplicated");
    }
}
