package com.rowad.documents;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.UtcTimestamp;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Authenticated progress and explicit retry for an already-issued document. */
@Service
public class DocumentRenderService {
    public static final String FAILED_MESSAGE = "تعذر تجهيز ملف الفاتورة، يرجى إعادة المحاولة.";
    public static final String RECEIPT_FAILED_MESSAGE =
            "تعذر تجهيز ملف الفاتورة الضريبية، يرجى إعادة المحاولة.";
    private final DocumentRepository documents;
    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutation;

    public DocumentRenderService(DocumentRepository documents, AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutation) {
        this.documents = documents;
        this.authorization = authorization;
        this.mutation = mutation;
    }

    public record Status(UUID documentId, String documentType, String number,
            String renderState, String jobState, int attempts, int maxAutomaticAttempts,
            UtcTimestamp nextAttemptAt, String message, boolean canRetry) {}

    @Transactional(readOnly = true)
    public Status status(DocumentRepository.Kind kind, UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.documentReadScope(actor);
        return response(authorizedView(kind, id, actor, scope, false));
    }

    @Transactional
    public Status retry(DocumentRepository.Kind kind, UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.documentReadScope(actor);
        mutation.admit();
        DocumentRepository.View view = authorizedView(kind, id, actor, scope, true);
        if ("READY".equals(view.renderState()) || "SUCCEEDED".equals(view.jobState())) {
            throw BusinessRuleException.conflict("RENDER_RETRY_UNAVAILABLE",
                    "إعادة تجهيز الملف غير متاحة في حالته الحالية.");
        }
        if (!"FAILED".equals(view.jobState())) return response(view);
        documents.retryFailed(kind, id);
        return response(documents.view(kind, id, false));
    }

    private DocumentRepository.View authorizedView(DocumentRepository.Kind kind, UUID id,
            Actor actor, ReadScope scope, boolean lock) {
        DocumentRepository.View view = documents.view(kind, id, lock);
        if (scope == ReadScope.OWN && !actor.id().equals(view.creatorId())) {
            throw BusinessRuleException.notFound("NOT_FOUND",
                    "لم يتم العثور على المورد المطلوب.");
        }
        return view;
    }

    private static Status response(DocumentRepository.View view) {
        boolean failed = "FAILED".equals(view.renderState());
        return new Status(view.documentId(), view.kind().name(), view.number(),
                view.renderState(), view.jobState(), view.attempts(),
                DocumentRepository.MAX_AUTOMATIC_ATTEMPTS,
                view.nextAttemptAt() == null ? null : new UtcTimestamp(view.nextAttemptAt()),
                failed ? view.kind() == DocumentRepository.Kind.INVOICE
                        ? FAILED_MESSAGE : RECEIPT_FAILED_MESSAGE : "",
                "FAILED".equals(view.jobState()) && !"READY".equals(view.renderState()));
    }
}
