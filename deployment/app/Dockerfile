# Historical compatibility recipe. backend/Dockerfile is canonical and is
# the source staged by deployment/scripts/build.ps1 for new app images.
# Build on the connected Linux/amd64 host; never build/pull on the offline LAN.
FROM eclipse-temurin:21.0.12_8-jre-noble@sha256:7739f0ffce786528961eea6bf46d9610ee968ac6127c9b2e93494757bdecce9f

ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    PLAYWRIGHT_DRIVER_DIR=/opt/rowad/playwright-driver \
    ROWAD_RENDERER_JAR=/opt/rowad/rowad-renderer.jar \
    JAVA_TOOL_OPTIONS="-Xms128m -Xmx512m"

# Playwright 1.63.0 and its matching Chromium headless shell/system libraries
# are installed during image BUILD, never at runtime. The Java dependency is
# already inside rowad-renderer.jar. No public browser/renderer service exists.
COPY backend/rowad-renderer.jar /opt/rowad/rowad-renderer.jar
RUN java -cp /opt/rowad/rowad-renderer.jar com.microsoft.playwright.CLI install-driver \
    && java -cp /opt/rowad/rowad-renderer.jar com.microsoft.playwright.CLI install --with-deps --only-shell chromium \
    && groupadd --gid 10001 rowad \
    && useradd --uid 10001 --gid 10001 --create-home rowad \
    && chown -R rowad:rowad /opt/rowad /ms-playwright

COPY --chown=10001:10001 backend/rowad-backend.jar /opt/rowad/rowad-backend.jar

USER 10001:10001
WORKDIR /opt/rowad
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/rowad/rowad-backend.jar"]
