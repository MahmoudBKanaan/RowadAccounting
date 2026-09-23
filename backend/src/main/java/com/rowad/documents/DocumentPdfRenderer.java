package com.rowad.documents;

import com.rowad.documents.render.LocalPdfRenderer;
import java.util.UUID;

/** Internal renderer boundary; workers never create a new business document. */
public interface DocumentPdfRenderer {
    boolean isConfigured();
    LocalPdfRenderer.Result render(UUID documentId, DocumentSnapshot snapshot);
}
