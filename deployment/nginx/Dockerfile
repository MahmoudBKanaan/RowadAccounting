# Compatibility copy of deployment/web.Dockerfile for earlier build notes.
# New release bundles use deployment/web.Dockerfile.
FROM nginx:1.28.0-alpine@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284

COPY web/ /usr/share/nginx/html/
COPY deployment/production.conf /etc/nginx/conf.d/default.conf

USER 101:101
EXPOSE 8443
