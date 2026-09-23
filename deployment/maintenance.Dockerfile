# Build from the offline release/out context. The matching PostgreSQL major is
# inherited from the exact production database base; no apt/curl/pull at run time.
FROM postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652

COPY --chmod=0555 maintenance/restic /usr/local/bin/restic
COPY --chmod=0555 deployment/maintenance-entrypoint.sh /usr/local/bin/rowad-maintenance
RUN groupadd --gid 10002 rowad-maintenance \
    && useradd --uid 10002 --gid 10002 --no-create-home --home-dir /tmp --shell /usr/sbin/nologin rowad-maintenance

ENV HOME=/tmp RESTIC_CACHE_DIR=/tmp/restic-cache
USER 10002:10002
ENTRYPOINT ["/usr/local/bin/rowad-maintenance"]
CMD ["versions"]
