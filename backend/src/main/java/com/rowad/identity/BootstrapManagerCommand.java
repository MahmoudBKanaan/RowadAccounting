package com.rowad.identity;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** Run explicitly on the local host with an ACL-protected, single-use secret file. */
public final class BootstrapManagerCommand {
    private BootstrapManagerCommand() {}

    public static void main(String[] args) {
        try {
            Map<String, String> options = Arrays.stream(args)
                    .map(value -> value.split("=", 2))
                    .filter(pair -> pair.length == 2 && pair[0].startsWith("--"))
                    .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
            String username = required(options, "--username");
            String displayName = required(options, "--display-name");
            Path secrets = Path.of(requiredEnvironment("ROWAD_SECRETS_DIR")).toRealPath();
            Path credentialFile = Path.of(required(options, "--credential-file")).toAbsolutePath();
            if (!Files.isRegularFile(credentialFile) || Files.isSymbolicLink(credentialFile)
                    || !credentialFile.toRealPath().startsWith(secrets)
                    || secrets.toString().toLowerCase(java.util.Locale.ROOT).contains("onedrive")) {
                throw new IllegalArgumentException("ملف التهيئة يجب أن يكون داخل مجلد أسرار محلي محمي.");
            }
            byte[] bytes = Files.readAllBytes(credentialFile);
            char[] credential = null;
            try {
                if (bytes.length > 512 || bytes.length == 0) {
                    throw new IllegalArgumentException("ملف كلمة المرور غير صالح.");
                }
                CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes));
                char[] decodedChars = new char[decoded.remaining()];
                decoded.get(decodedChars);
                int length = decodedChars.length;
                if (length > 0 && decodedChars[length - 1] == '\n') length--;
                if (length > 0 && decodedChars[length - 1] == '\r') length--;
                credential = Arrays.copyOf(decodedChars, length);
                Arrays.fill(decodedChars, '\0');
                if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
                DriverManagerDataSource source = new DriverManagerDataSource(
                        requiredEnvironment("ROWAD_DB_URL"),
                        requiredEnvironment("ROWAD_DB_RUNTIME_USER"),
                        requiredEnvironment("ROWAD_DB_RUNTIME_PASSWORD"));
                JdbcTemplate jdbc = new JdbcTemplate(source);
                Integer markerRows = jdbc.queryForObject(
                        "SELECT count(*) FROM manager_bootstrap WHERE singleton_id = 1", Integer.class);
                if (markerRows == null || markerRows != 1) {
                    throw new IllegalStateException("يجب تطبيق ترحيل قاعدة البيانات ١٣ قبل التهيئة.");
                }
                new BootstrapManagerInitializer(jdbc, new DataSourceTransactionManager(source),
                        new PasswordService()).bootstrap(username, displayName, credential);
            } finally {
                Arrays.fill(bytes, (byte) 0);
                if (credential != null) Arrays.fill(credential, '\0');
            }
            try {
                Files.delete(credentialFile);
            } catch (java.io.IOException deletionFailure) {
                System.err.println("تم إنشاء المدير، لكن تعذر حذف ملف التهيئة المحدد؛ احذفه يدوياً الآن.");
                System.exit(1);
            }
            System.out.println("تم إنشاء المدير الأول. يجب تغيير كلمة المرور المؤقتة خلال ٢٤ ساعة.");
        } catch (Exception failure) {
            System.err.println("فشلت تهيئة المدير الأول. تحقق من الحالة المحلية والملف المحمي؛ لم تُطبع كلمة المرور.");
            System.exit(1);
        }
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + key);
        return value;
    }

    private static String requiredEnvironment(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + key);
        return value;
    }
}
