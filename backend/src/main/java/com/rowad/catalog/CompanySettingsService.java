package com.rowad.catalog;

import com.rowad.documents.CompanySnapshotInput;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.SafeText;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Versioned current settings; historical documents use copied issue-time values. */
@Service
public class CompanySettingsService {
    public static final String CURRENCY = "SAR";
    public static final String TIME_ZONE = "Asia/Riyadh";
    private final CompanySettingsRepository repository;
    private final AuthorizationPolicy authorization;
    private final CompanySettingsAccess access;
    private final BusinessMutationInterceptor mutations;
    private final TransactionTemplate transactions;

    public CompanySettingsService(CompanySettingsRepository repository,
            AuthorizationPolicy authorization, CompanySettingsAccess access,
            BusinessMutationInterceptor mutations, PlatformTransactionManager manager) {
        this.repository = repository;
        this.authorization = authorization;
        this.access = access;
        this.mutations = mutations;
        this.transactions = new TransactionTemplate(manager);
    }

    public record SettingsView(String legalName, String commercialRegistration,
            String vatRegistration, String address, String phone, String email,
            String website, String currency, String timeZone, UUID logoAssetId,
            Integer logoVersion, long version, Instant updatedAt) {
        static SettingsView from(CompanySettingsRepository.Row row) {
            return new SettingsView(row.legalName(), row.commercialRegistration(),
                    row.vatRegistration(), row.address(), row.phone(), row.email(),
                    row.website(), CURRENCY, TIME_ZONE, row.logoAssetId(),
                    row.logoVersion(), row.version(), row.updatedAt());
        }
    }

    public record SettingsInput(String legalName, String commercialRegistration,
            String vatRegistration, String address, String phone, String email,
            String website) {}

    public SettingsView read() {
        requireManage();
        return SettingsView.from(required(""));
    }

    public SettingsView update(long expectedVersion, SettingsInput input) {
        requireManage();
        Values values = validate(input);
        return transactions.execute(status -> {
            mutations.admit();
            CompanySettingsRepository.Row old = required(" FOR UPDATE");
            if (old.version() != expectedVersion) throw stale();
            if (repository.update(expectedVersion, values.legalName(),
                    values.commercialRegistration(), values.vatRegistration(),
                    values.address(), values.phone(), values.email(), values.website()) != 1) {
                throw stale();
            }
            return SettingsView.from(required(""));
        });
    }

    /** Must be called by the future invoice/receipt issue command in its transaction. */
    public CompanySnapshotInput snapshotForIssue() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Document snapshot requires an issue transaction");
        }
        CompanySettingsRepository.Row row = required(" FOR SHARE");
        return new CompanySnapshotInput(row.legalName(), row.commercialRegistration(),
                row.vatRegistration(), row.address(), row.phone(), row.email(),
                row.website(), CURRENCY, TIME_ZONE, row.logoAssetId(),
                row.logoVersion(), row.version());
    }

    private void requireManage() {
        authorization.currentActor();
        access.requireManage();
    }

    private CompanySettingsRepository.Row required(String lock) {
        CompanySettingsRepository.Row row = repository.current(lock);
        if (row == null) throw BusinessRuleException.unavailable("COMPANY_SETTINGS_MISSING",
                "إعدادات الشركة غير متاحة. لا يمكن إصدار مستند جديد.");
        return row;
    }

    private static Values validate(SettingsInput input) {
        if (input == null) throw invalid("COMPANY_INPUT_REQUIRED", "بيانات الشركة مطلوبة.");
        String name = requiredText(input.legalName(), 200, "COMPANY_NAME_INVALID",
                "اسم الشركة مطلوب وبحد أقصى ٢٠٠ حرف.");
        String cr = requiredText(input.commercialRegistration(), 30, "COMPANY_CR_INVALID",
                "رقم السجل التجاري مطلوب وبحد أقصى ٣٠ رقماً.");
        String vat = requiredText(input.vatRegistration(), 30, "COMPANY_VAT_INVALID",
                "رقم التسجيل الضريبي مطلوب وبحد أقصى ٣٠ رقماً.");
        if (!cr.matches("[0-9]{1,30}") || !vat.matches("[0-9]{1,30}")) {
            throw invalid("COMPANY_REGISTRATION_INVALID",
                    "أرقام السجل والتسجيل الضريبي يجب أن تتكون من أرقام لاتينية فقط.");
        }
        String address = requiredText(input.address(), 500, "COMPANY_ADDRESS_INVALID",
                "العنوان مطلوب وبحد أقصى ٥٠٠ حرف.");
        String phone = optionalText(input.phone(), 50, "COMPANY_PHONE_INVALID",
                "رقم هاتف الشركة غير صالح أو يتجاوز ٥٠ حرفاً.");
        String email = optionalText(input.email(), 254, "COMPANY_EMAIL_INVALID",
                "بريد الشركة الإلكتروني غير صالح أو يتجاوز ٢٥٤ حرفاً.");
        String website = optionalText(input.website(), 255, "COMPANY_WEBSITE_INVALID",
                "موقع الشركة غير صالح أو يتجاوز ٢٥٥ حرفاً.");
        if (phone != null && !phone.matches("[+0-9 ()-]{3,50}")) {
            throw invalid("COMPANY_PHONE_INVALID", "رقم هاتف الشركة غير صالح.");
        }
        if (email != null && !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw invalid("COMPANY_EMAIL_INVALID", "بريد الشركة الإلكتروني غير صالح.");
        }
        if (website != null) {
            try {
                URI uri = URI.create(website);
                if (!("https".equalsIgnoreCase(uri.getScheme())
                        || "http".equalsIgnoreCase(uri.getScheme()))
                        || uri.getHost() == null || uri.getUserInfo() != null) {
                    throw new IllegalArgumentException("Unsupported website URL");
                }
            } catch (IllegalArgumentException ex) {
                throw invalid("COMPANY_WEBSITE_INVALID", "موقع الشركة يجب أن يكون رابط ويب صالحاً.");
            }
        }
        return new Values(name, cr, vat, address, phone, email, website);
    }

    private static String requiredText(String raw, int max, String code, String message) {
        String value = optionalText(raw, max, code, message);
        if (value == null) throw invalid(code, message);
        return value;
    }

    private static String optionalText(String raw, int max, String code, String message) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.strip();
        if (value.codePointCount(0, value.length()) > max || !SafeText.isSafe(value)
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid(code, message);
        }
        return value;
    }

    private static BusinessRuleException invalid(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }

    private static BusinessRuleException stale() {
        return BusinessRuleException.conflict("STALE_VERSION",
                "تغيرت إعدادات الشركة. حدّث البيانات قبل إعادة المحاولة.");
    }

    private record Values(String legalName, String commercialRegistration,
            String vatRegistration, String address, String phone, String email,
            String website) {}
}
