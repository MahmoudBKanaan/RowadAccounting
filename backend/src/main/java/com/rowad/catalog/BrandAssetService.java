package com.rowad.catalog;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.SafeText;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Approved static raster only; each upload is immutable and settings selects a version. */
@Service
public class BrandAssetService {
    private final BrandAssetRepository assets;
    private final CompanySettingsRepository settings;
    private final AuthorizationPolicy authorization;
    private final CompanySettingsAccess access;
    private final ApprovedLogoPolicy approvals;
    private final BusinessMutationInterceptor mutations;
    private final TransactionTemplate transactions;

    public BrandAssetService(BrandAssetRepository assets, CompanySettingsRepository settings,
            AuthorizationPolicy authorization, CompanySettingsAccess access,
            ApprovedLogoPolicy approvals, BusinessMutationInterceptor mutations,
            PlatformTransactionManager manager) {
        this.assets = assets;
        this.settings = settings;
        this.authorization = authorization;
        this.access = access;
        this.approvals = approvals;
        this.mutations = mutations;
        this.transactions = new TransactionTemplate(manager);
    }

    public enum Variant { FULL_COLOR, MONOCHROME, MONOGRAM }
    public record AssetView(UUID id, String variant, int version, String filename,
            String checksumSha256, int width, int height, long companySettingsVersion) {}
    public record UploadResult(AssetView asset, boolean created) {}

    public UploadResult uploadAndActivate(String variantText, String filename,
            InputStream stream, long expectedSettingsVersion) {
        requireManage();
        Variant variant;
        try { variant = Variant.valueOf(variantText); }
        catch (IllegalArgumentException | NullPointerException ex) {
            throw BusinessRuleException.invalidInput("LOGO_VARIANT_INVALID", "نوع الشعار غير صالح.");
        }
        String safeFilename = safeFilename(filename);
        byte[] image;
        try { image = stream.readNBytes(SafeLogoPng.MAX_BYTES + 1); }
        catch (IOException ex) {
            throw BusinessRuleException.invalidInput("LOGO_READ_FAILED", "تعذر قراءة ملف الشعار.");
        }
        if (image.length > SafeLogoPng.MAX_BYTES) {
            throw BusinessRuleException.tooLarge("LOGO_TOO_LARGE", "حجم الشعار يتجاوز ٢ ميغابايت.");
        }
        SafeLogoPng.Dimensions dimensions = SafeLogoPng.verify(image);
        String checksum = sha256(image);
        approvals.requireApproved(variant.name(), checksum);
        return transactions.execute(status -> {
            mutations.admit();
            CompanySettingsRepository.Row current = settings.current(" FOR UPDATE");
            if (current == null) throw BusinessRuleException.unavailable("COMPANY_SETTINGS_MISSING",
                    "إعدادات الشركة غير متاحة. لم يُحفظ الشعار.");
            BrandAssetRepository.Asset existing = assets.findByChecksum(variant.name(), checksum);
            boolean sameActive = existing != null && existing.id().equals(current.logoAssetId())
                    && Integer.valueOf(existing.version()).equals(current.logoVersion());
            if (current.version() != expectedSettingsVersion && !sameActive) throw stale();
            boolean created = false;
            BrandAssetRepository.Asset selected = existing;
            if (selected == null) {
                int version = assets.nextVersion(variant.name());
                UUID id = UUID.randomUUID();
                assets.insert(id, variant.name(), version, safeFilename, checksum, image);
                selected = assets.find(id);
                created = true;
            }
            long settingsVersion = current.version();
            if (!sameActive) {
                if (settings.selectLogo(current.version(), selected.id(), selected.version()) != 1) {
                    throw stale();
                }
                settingsVersion += 1;
            }
            return new UploadResult(new AssetView(selected.id(), selected.code(),
                    selected.version(), selected.filename(), selected.checksum(),
                    dimensions.width(), dimensions.height(), settingsVersion), created);
        });
    }

    /** Only the currently selected image is served to the settings screen. */
    public byte[] activeImage(UUID id) {
        requireManage();
        CompanySettingsRepository.Row current = settings.current("");
        if (current == null || !id.equals(current.logoAssetId())) throw unavailable();
        BrandAssetRepository.Asset asset = assets.find(id);
        if (asset == null || !Integer.valueOf(asset.version()).equals(current.logoVersion())) {
            throw unavailable();
        }
        return Arrays.copyOf(asset.imageData(), asset.imageData().length);
    }

    private void requireManage() {
        authorization.currentActor();
        access.requireManage();
    }

    private static String safeFilename(String raw) {
        if (raw == null || !SafeText.isSafe(raw)) {
            throw BusinessRuleException.invalidInput("LOGO_FILENAME_INVALID", "اسم ملف الشعار غير صالح.");
        }
        String last = raw.replace('\\', '/');
        last = last.substring(last.lastIndexOf('/') + 1);
        String value = Normalizer.normalize(last.strip(), Normalizer.Form.NFC)
                .replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        if (value.isBlank() || value.length() > 255 || !value.toLowerCase().endsWith(".png")) {
            throw BusinessRuleException.invalidInput("LOGO_FILENAME_INVALID",
                    "اسم الشعار يجب أن ينتهي بـ PNG وألا يتجاوز ٢٥٥ حرفاً.");
        }
        return value;
    }

    private static String sha256(byte[] image) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static BusinessRuleException stale() {
        return BusinessRuleException.conflict("STALE_VERSION",
                "تغيرت إعدادات الشركة أو الشعار. حدّث الصفحة قبل إعادة المحاولة.");
    }

    private static BusinessRuleException unavailable() {
        return BusinessRuleException.notFound("LOGO_UNAVAILABLE", "الشعار المطلوب غير متاح.");
    }
}
