package com.rowad.documents.render;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;

/** Remove Chromium's redundant per-glyph Arabic replacement text. Font
 * ToUnicode mappings retain the text; drawing operations remain unchanged. */
final class SearchablePdfText {
    private SearchablePdfText() {}

    static byte[] normalize(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            boolean changed = false;
            Set<COSStream> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (var page : document.getPages()) {
                var tokens = correctedTokens(page);
                if (tokens != null) {
                    var stream = new PDStream(document);
                    try (var out = stream.createOutputStream(COSName.FLATE_DECODE)) {
                        new ContentStreamWriter(out).writeTokens(tokens);
                    }
                    page.setContents(stream);
                    changed = true;
                }
                changed |= normalizeForms(page.getResources(), visited);
            }
            if (!changed) return pdf;
            var out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private static boolean normalizeForms(PDResources resources, Set<COSStream> visited) throws IOException {
        if (resources == null) return false;
        boolean changed = false;
        for (var name : resources.getXObjectNames()) {
            if (resources.getXObject(name) instanceof PDFormXObject form && visited.add(form.getCOSObject())) {
                var tokens = correctedTokens(form);
                if (tokens != null) {
                    try (var out = form.getContentStream().createOutputStream(COSName.FLATE_DECODE)) {
                        new ContentStreamWriter(out).writeTokens(tokens);
                    }
                    changed = true;
                }
                changed |= normalizeForms(form.getResources(), visited);
            }
        }
        return changed;
    }

    private static java.util.List<Object> correctedTokens(PDContentStream stream) throws IOException {
        var tokens = new PDFStreamParser(stream).parse();
        boolean changed = false;
        for (int i = 2; i < tokens.size(); i++) {
            if (tokens.get(i) instanceof Operator op && op.getName().equals("BDC")
                    && COSName.getPDFName("Span").equals(tokens.get(i - 2))
                    && tokens.get(i - 1) instanceof COSDictionary properties) {
                String text = properties.getString(COSName.ACTUAL_TEXT);
                if (text != null && text.codePointCount(0, text.length()) <= 4 && !text.isEmpty()
                        && text.codePoints().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC)) {
                    properties.removeItem(COSName.ACTUAL_TEXT);
                    changed = true;
                }
            }
        }
        return changed ? tokens : null;
    }
}
