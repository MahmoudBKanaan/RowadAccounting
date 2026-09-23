# Build context: tested release/out. The backend and renderer JARs already
# contain their pinned Java dependencies, retained templates, CSS and Almarai
# fonts. Build this image while connected; the offline host only loads it.
FROM eclipse-temurin:21.0.12_8-jre-noble@sha256:7739f0ffce786528961eea6bf46d9610ee968ac6127c9b2e93494757bdecce9f

ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    PLAYWRIGHT_DRIVER_DIR=/opt/rowad/playwright-driver \
    ROWAD_RENDERER_JAR=/opt/rowad/rowad-renderer.jar \
    ROWAD_UPLOAD_ROOT=/var/lib/rowad/uploads \
    ROWAD_REPORT_TEMP_ROOT=/var/lib/rowad/reports-temp \
    ROWAD_MULTIPART_TEMP_ROOT=/var/lib/rowad/uploads/multipart-temp \
    HOME=/tmp \
    XDG_CACHE_HOME=/tmp/rowad-cache \
    XDG_CONFIG_HOME=/tmp/rowad-config \
    SPRING_PROFILES_ACTIVE=prod \
    SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080 \
    TZ=Asia/Riyadh \
    JAVA_TOOL_OPTIONS="-Xms128m -Xmx512m"

# The matching Playwright 1.63.0 driver, Chromium headless shell and required
# Linux libraries are installed at image BUILD time, not container startup.
# Do not place credentials or the source checkout in this build context.
COPY backend/rowad-renderer.jar /opt/rowad/rowad-renderer.jar
RUN java -cp /opt/rowad/rowad-renderer.jar com.microsoft.playwright.CLI install-driver \
    && java -cp /opt/rowad/rowad-renderer.jar com.microsoft.playwright.CLI install --with-deps --only-shell chromium \
    && command -v bash \
    && command -v curl \
    && groupadd --gid 10001 rowad \
    && useradd --uid 10001 --gid 10001 --create-home rowad \
    && mkdir -p /var/lib/rowad/uploads/multipart-temp /var/lib/rowad/reports-temp /var/log/rowad \
    && chown -R 10001:10001 /opt/rowad /ms-playwright /var/lib/rowad /var/log/rowad

COPY --chown=10001:10001 backend/rowad-backend.jar /opt/rowad/rowad-backend.jar

USER 10001:10001
WORKDIR /opt/rowad
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/rowad/rowad-backend.jar"]
