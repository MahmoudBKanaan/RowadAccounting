package com.rowad.documents;

import com.rowad.catalog.BrandAssetRepository;
import com.rowad.catalog.CompanySettingsService;
import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.operations.BusinessRuleException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Reads a saved unpaid order and prepares a non-financial quotation. */
@Service
public class OrderQuotationService {
    private final AuthorizationPolicy authorization;
    private final InvoiceIssueRepository orders;
    private final CompanySettingsService company;
    private final BrandAssetRepository assets;
    private final LocalPdfRenderer renderer;
    private final JdbcTemplate jdbc;

    public OrderQuotationService(AuthorizationPolicy authorization,
            InvoiceIssueRepository orders, CompanySettingsService company,
            BrandAssetRepository assets, LocalPdfRenderer renderer, JdbcTemplate jdbc) {
        this.authorization = authorization;
        this.orders = orders;
        this.company = company;
        this.assets = assets;
        this.renderer = renderer;
        this.jdbc = jdbc;
    }

    public record Prepared(UUID orderId, String number, long version, String html) {}

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Prepared prepare(UUID orderId) {
        var actor = authorization.currentActor();
        ReadScope scope = authorization.documentReadScope(actor);
        var order = orders.read(orderId);
        if (scope == ReadScope.OWN && !actor.id().equals(order.creatorId())) {
            throw BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
        }
        if (!"PENDING_PAYMENT".equals(order.status())) throw stateChanged();
        CompanySnapshotInput settings = company.snapshotForIssue();
        LogoSnapshotInput logo = null;
        if (settings.logoAssetId() != null) {
            var asset = assets.find(settings.logoAssetId());
            if (asset == null || asset.version() != settings.logoVersion()) {
                throw BusinessRuleException.unavailable("QUOTATION_LOGO_MISSING",
                        "شعار الشركة المعتمد غير متاح. تعذرت طباعة عرض السعر.");
            }
            logo = new LogoSnapshotInput(asset.id(), asset.version(),
                    asset.checksum(), asset.imageData());
        }
        String html = InvoiceTemplateV2.renderQuotation(settings, order.document(), logo);
        return new Prepared(order.id(), "Q-" + order.document().orderNumber(),
                order.version(), html);
    }

    public byte[] print(Prepared prepared) {
        byte[] pdf = renderer.renderReportHtml(prepared.html());
        // Rendering can take time; never hand out a stale quote if the order changed.
        Long currentVersion = jdbc.query("SELECT version FROM sales_order "
                + "WHERE id=? AND status='PENDING_PAYMENT'", result -> result.next()
                        ? result.getLong(1) : null, prepared.orderId());
        if (currentVersion == null || currentVersion != prepared.version()) throw stateChanged();
        return pdf;
    }

    private static BusinessRuleException stateChanged() {
        return BusinessRuleException.conflict("QUOTATION_ORDER_STATE",
                "تغير الطلب أو تم تأكيد سداده. حدّث الصفحة قبل طباعة عرض السعر.");
    }
}
