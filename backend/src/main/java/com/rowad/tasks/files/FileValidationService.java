package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import org.springframework.stereotype.Service;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Streams into a new UUID path and validates content before it can be accepted. */
@Service
public final class FileValidationService {
    private static final int PREFIX_BYTES = 8192;
    private static final Set<String> ZIP_NATIVE = Set.of("idml", "xd", "mogrt");
    private static final Set<String> XML_NATIVE = Set.of("aepx", "sesx", "xfl");
    private static final Set<String> OPAQUE_ADOBE = Set.of("ai", "ait", "indd",
            "indt", "aep", "aet", "prproj", "prtl", "fla");
    private static final Set<String> OPAQUE_OTHER = Set.of("raw", "obj", "mtl", "fbx", "stl");
    private final UploadPolicy policy;
    private final FilenamePolicy filenames;

    public FileValidationService(UploadPolicy policy, FilenamePolicy filenames) {
        this.policy = policy;
        this.filenames = filenames;
    }

    public record ValidatedFile(String displayName, String extension, String classification,
            long byteSize, String sha256) {}

    public ValidatedFile validateAndCopy(InputStream source, String submittedName, Path target)
            throws IOException {
        FilenamePolicy.SafeName safe = filenames.requireSafe(submittedName);
        byte[] prefix = source.readNBytes(PREFIX_BYTES);
        policy.requireSupported(safe.displayName(), prefix);
        MessageDigest digest = sha256();
        try {
            long bytes;
            try (InputStream all = new SequenceInputStream(new ByteArrayInputStream(prefix), source);
                    FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE);
                    DigestOutputStream output = new DigestOutputStream(
                            Channels.newOutputStream(channel), digest)) {
                bytes = policy.copyBounded(all, output);
                output.flush();
                channel.force(true);
            }
            if (Files.size(target) != bytes) throw BusinessRuleException.conflict(
                    "UPLOAD_SIZE_MISMATCH", "تعذر التحقق من حجم الملف المرفوع.");
            String classification = classify(safe.extension(), prefix, target);
            return new ValidatedFile(safe.displayName(), safe.extension(), classification,
                    bytes, HexFormat.of().formatHex(digest.digest()));
        } catch (IOException | RuntimeException failure) {
            try { Files.deleteIfExists(target); } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private String classify(String ext, byte[] prefix, Path stored) throws IOException {
        if (ZIP_NATIVE.contains(ext) || ext.equals("zip")) {
            if (!starts(prefix, "PK\003\004") && !starts(prefix, "PK\005\006")) return unsupported();
            validateArchive(stored);
            return ext.equals("zip") ? "application/zip" : "application/vnd.adobe.package";
        }
        if (ext.equals("svg") || XML_NATIVE.contains(ext)) {
            validatePassiveXml(stored, ext.equals("svg"));
            return ext.equals("svg") ? "image/svg+xml" : "application/vnd.adobe.opaque+xml";
        }
        if (ext.equals("pdf")) {
            if (!starts(prefix, "%PDF-")) return unsupported();
            rejectPdfActions(stored);
            return "application/pdf";
        }
        if (ext.equals("eps") || ext.equals("epsf")) {
            if (!starts(prefix, "%!PS-Adobe")) return unsupported();
            return "application/postscript";
        }
        if (ext.equals("psd") || ext.equals("psb")) {
            if (!starts(prefix, "8BPS") || prefix.length < 6
                    || prefix[4] != 0 || prefix[5] != (ext.equals("psd") ? 1 : 2)) {
                return unsupported();
            }
            return "image/vnd.adobe.photoshop";
        }
        if (ext.equals("jpg") || ext.equals("jpeg")) {
            if (!starts(prefix, new byte[] {(byte)0xff,(byte)0xd8,(byte)0xff})) return unsupported();
            return "image/jpeg";
        }
        if (ext.equals("png")) {
            if (!starts(prefix, new byte[] {(byte)0x89,'P','N','G',13,10,26,10})) return unsupported();
            return "image/png";
        }
        if (ext.equals("gif")) {
            if (!starts(prefix, "GIF87a") && !starts(prefix, "GIF89a")) return unsupported();
            return "image/gif";
        }
        if (ext.equals("bmp")) {
            if (!starts(prefix, "BM")) return unsupported();
            return "image/bmp";
        }
        if (ext.equals("webp")) {
            if (!starts(prefix, "RIFF") || !at(prefix, 8, "WEBP")) return unsupported();
            return "image/webp";
        }
        if (Set.of("tif", "tiff", "dng", "nef", "arw", "cr2").contains(ext)) {
            if (!tiff(prefix)) return unsupported();
            return "image/tiff";
        }
        if (Set.of("heic", "heif", "cr3", "mp4", "mov").contains(ext)) {
            if (!at(prefix, 4, "ftyp")) return unsupported();
            return ext.equals("mp4") || ext.equals("mov") ? "video/mp4"
                    : "image/heif";
        }
        if (ext.equals("avi") || ext.equals("wav")) {
            if (!starts(prefix, "RIFF") || !at(prefix, 8, ext.equals("avi") ? "AVI " : "WAVE"))
                return unsupported();
            return ext.equals("avi") ? "video/x-msvideo" : "audio/wav";
        }
        if (ext.equals("aif") || ext.equals("aiff")) {
            if (!starts(prefix, "FORM") || !at(prefix, 8, "AIFF")) return unsupported();
            return "audio/aiff";
        }
        if (ext.equals("mxf")) {
            if (!starts(prefix, new byte[] {6,14,43,52})) return unsupported();
            return "application/mxf";
        }
        if (ext.equals("mp3")) {
            if (!starts(prefix, "ID3") && !(prefix.length > 1
                    && (prefix[0] & 0xff) == 0xff && (prefix[1] & 0xe0) == 0xe0))
                return unsupported();
            return "audio/mpeg";
        }
        if (OPAQUE_ADOBE.contains(ext)) {
            // Native files are stored/downloaded only. No server-side opening or preview.
            return "application/vnd.adobe.opaque";
        }
        if (OPAQUE_OTHER.contains(ext)) return "application/octet-stream";
        return unsupported();
    }

    private static void validateArchive(Path stored) throws IOException {
        try (ZipFile zip = new ZipFile(stored.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > 10_000) unsupported();
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("/") || name.contains("\\") || name.contains("../")
                        || name.startsWith("../") || name.matches("^[a-z]:.*")
                        || name.matches("(?s).*\\.(exe|dll|bat|cmd|ps1|vbs|js|jsx|jsxbin|msi)$")) {
                    unsupported();
                }
            }
        } catch (java.util.zip.ZipException ex) {
            unsupported();
        }
    }

    private static void validatePassiveXml(Path stored, boolean svg) throws IOException {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.newSAXParser().parse(stored.toFile(), new DefaultHandler() {
                private boolean root;
                @Override public void startElement(String uri, String local, String qName,
                        Attributes attrs) throws SAXException {
                    String element = local.isEmpty() ? qName : local;
                    element = element.toLowerCase(Locale.ROOT);
                    if (!root) {
                        root = true;
                        if (svg && !element.equals("svg")) throw new SAXException("Not SVG");
                    }
                    if (element.equals("script") || element.equals("foreignobject")
                            || element.equals("iframe") || element.equals("object")
                            || element.equals("style") || element.startsWith("animate"))
                        throw new SAXException("Active content");
                    for (int i = 0; i < attrs.getLength(); i++) {
                        String attr = attrs.getLocalName(i).isEmpty()
                                ? attrs.getQName(i) : attrs.getLocalName(i);
                        String value = attrs.getValue(i).trim().toLowerCase(Locale.ROOT);
                        if (attr.toLowerCase(Locale.ROOT).startsWith("on")
                                || value.contains("javascript:") || value.contains("data:")
                                || value.contains("url(") || value.contains("expression(")
                                || (svg && (attr.equalsIgnoreCase("href")
                                        || attr.equalsIgnoreCase("src"))
                                        && !value.startsWith("#"))) {
                            throw new SAXException("Active reference");
                        }
                    }
                }
                @Override public void processingInstruction(String target, String data)
                        throws SAXException {
                    throw new SAXException("Processing instruction not allowed");
                }
            });
        } catch (Exception ex) {
            unsupported();
        }
    }

    private static void rejectPdfActions(Path stored) throws IOException {
        // Block common active PDF action dictionaries without rendering the file.
        byte[] buffer = new byte[64 * 1024];
        String carry = "";
        try (InputStream input = Files.newInputStream(stored)) {
            int n;
            while ((n = input.read(buffer)) != -1) {
                String part = carry + new String(buffer, 0, n, StandardCharsets.ISO_8859_1)
                        .toLowerCase(Locale.ROOT);
                if (part.contains("/javascript") || part.contains("/launch")
                        || part.contains("/openaction") || part.contains("/embeddedfile"))
                    unsupported();
                carry = part.substring(Math.max(0, part.length() - 32));
            }
        }
    }

    private static boolean tiff(byte[] p) {
        return starts(p, new byte[] {'I','I',42,0})
                || starts(p, new byte[] {'M','M',0,42})
                || starts(p, new byte[] {'I','I',43,0})
                || starts(p, new byte[] {'M','M',0,43});
    }
    private static boolean starts(byte[] p, String s) {
        return starts(p, s.getBytes(StandardCharsets.US_ASCII));
    }
    private static boolean starts(byte[] p, byte[] s) {
        return at(p, 0, s);
    }
    private static boolean at(byte[] p, int offset, String s) {
        return at(p, offset, s.getBytes(StandardCharsets.US_ASCII));
    }
    private static boolean at(byte[] p, int offset, byte[] s) {
        if (p.length < offset + s.length) return false;
        for (int i = 0; i < s.length; i++) if (p[offset + i] != s[i]) return false;
        return true;
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static <T> T unsupported() {
        throw BusinessRuleException.unsupportedFormat("UNSUPPORTED_DESIGN_FILE",
                "صيغة الملف أو محتواه غير مدعوم.");
    }
}
