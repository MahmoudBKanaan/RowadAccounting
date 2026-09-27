package com.rowad.documents;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.operations.BusinessRuleException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only PDF access; no renderer, number service or command dependency. */
@Service
public class DocumentQueryService {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public DocumentQueryService(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    public record PdfFile(String number, String orderNumber, String templateVersion,
            String paymentStatus, byte[] bytes) {
        public PdfFile { bytes = Arrays.copyOf(bytes, bytes.length); }
        @Override public byte[] bytes() { return Arrays.copyOf(bytes, bytes.length); }
    }

    private record Stored(String number, String orderNumber, String templateVersion,
            String state, byte[] bytes, String paymentStatus) {}

    @Transactional(readOnly = true)
    public PdfFile invoice(UUID id) { return read(DocumentRepository.Kind.INVOICE, id); }

    @Transactional(readOnly = true)
    public PdfFile receipt(UUID id) { return read(DocumentRepository.Kind.RECEIPT, id); }

    private PdfFile read(DocumentRepository.Kind kind, UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.documentReadScope(actor);
        String table = kind == DocumentRepository.Kind.INVOICE ? "invoice" : "receipt";
        String query = "SELECT d.number,lpad(o.number_value::text,8,'0'),"
                + "d.template_version,d.render_state,d.pdf_bytes,o.status FROM " + table + " d "
                + "JOIN sales_order o ON o.id=d.order_id WHERE d.id=?";
        List<Stored> found = scope == ReadScope.ALL
                ? jdbc.query(query, (row, index) -> new Stored(row.getString(1),
                        row.getString(2), row.getString(3), row.getString(4),
                        row.getBytes(5), row.getString(6)), id)
                : jdbc.query(query + " AND o.created_by=?", (row, index) -> new Stored(
                        row.getString(1), row.getString(2), row.getString(3),
                        row.getString(4), row.getBytes(5), row.getString(6)),
                        id, actor.id());
        if (found.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        Stored document = found.getFirst();
        if ("READY".equals(document.state()) && document.bytes() != null) {
            return new PdfFile(document.number(), document.orderNumber(),
                    document.templateVersion(), document.paymentStatus(), document.bytes());
        }
        if ("FAILED".equals(document.state())) {
            throw BusinessRuleException.conflict("DOCUMENT_PDF_FAILED",
                    kind == DocumentRepository.Kind.INVOICE
                            ? DocumentRenderService.FAILED_MESSAGE
                            : DocumentRenderService.RECEIPT_FAILED_MESSAGE);
        }
        if ("PENDING".equals(document.state())) {
            throw BusinessRuleException.conflict("DOCUMENT_PDF_PENDING",
                    kind == DocumentRepository.Kind.INVOICE
                            ? "ملف الفاتورة قيد التجهيز. حاول مرة أخرى بعد اكتماله."
                            : "ملف الفاتورة الضريبية قيد التجهيز. حاول مرة أخرى بعد اكتماله.");
        }
        throw new IllegalStateException("Invalid persisted document PDF state");
    }
}
