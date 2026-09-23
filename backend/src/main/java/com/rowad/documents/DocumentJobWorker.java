package com.rowad.documents;

import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.operations.LocalWorkRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** One claim at a time; every state change commits independently of rendering. */
@Component
public class DocumentJobWorker {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentJobWorker.class);
    private final DocumentRepository documents;
    private final DocumentSnapshotStore snapshots;
    private final DocumentPdfRenderer renderer;
    private final LocalWorkRegistry localWork;
    private final String workerId = "renderer-" + UUID.randomUUID().toString().substring(0, 12);

    public DocumentJobWorker(DocumentRepository documents, DocumentSnapshotStore snapshots,
            DocumentPdfRenderer renderer, LocalWorkRegistry localWork) {
        this.documents = documents;
        this.snapshots = snapshots;
        this.renderer = renderer;
        this.localWork = localWork;
    }

    @Scheduled(fixedDelayString = "${rowad.documents.poll-ms:500}")
    public void poll() {
        if (!renderer.isConfigured()) return; // Build/test shells may lack the helper artifact.
        try {
            processOne();
        } catch (RuntimeException failure) {
            // No snapshot HTML, customer text, child stderr or tokens in general logs.
            LOG.warn("Document worker cycle failed: {}", failure.getClass().getSimpleName());
        }
    }

    /** Returns false if no due work, maintenance is active, or the renderer is absent. */
    public boolean processOne() {
        if (!renderer.isConfigured()) return false;
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        if (ticket == null) return false;
        try (ticket) {
            DocumentRepository.Claim claim = documents.claimNext(workerId);
            if (claim == null) return false;
            try {
                DocumentSnapshot snapshot = claim.kind() == DocumentRepository.Kind.INVOICE
                        ? snapshots.loadInvoice(claim.documentId())
                        : snapshots.loadReceipt(claim.documentId());
                LocalPdfRenderer.Result result = renderer.render(claim.documentId(), snapshot);
                if (!claim.documentId().equals(result.documentId())
                        || !snapshot.templateVersion().equals(result.templateVersion())) {
                    throw new IllegalStateException("Renderer identity mismatch");
                }
                documents.complete(claim, result.pdf(), result.sha256());
            } catch (Exception renderFailure) {
                documents.fail(claim, "RENDER_FAILED");
            }
            return true;
        }
    }
}
