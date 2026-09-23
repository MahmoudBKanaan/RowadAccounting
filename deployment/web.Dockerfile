# Build context: the tested release/out bundle, not the source checkout.
# Its web/ directory is produced from frontend/package-lock.json by the
# pinned offline Node/npm build. No package manager or development server runs
# in this image or at container startup.
FROM nginx:1.28.0-alpine@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284

COPY web/ /usr/share/nginx/html/
COPY deployment/production.conf /etc/nginx/conf.d/default.conf

USER 101:101
EXPOSE 8443
