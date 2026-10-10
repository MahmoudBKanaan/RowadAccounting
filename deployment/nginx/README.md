# Reverse-proxy configuration location

Production images are packaged only through
`deployment/scripts/package-release.ps1`; see [packaging.md](../../docs/packaging.md).
The obsolete Dockerfile in this directory was removed. The sole web recipe
is `deployment/web.Dockerfile`.

`dev.conf` serves the built development shell and same-origin `/api/` through
loopback-only HTTPS on port 8443. It uses a disposable self-signed localhost
certificate supplied by a read-only bind mount from a non-synced local folder.
`production.conf` is copied by `deployment/web.Dockerfile` from the tested
`release/out` build context into the digest-pinned Nginx image, alongside only
the generated static `web/` bundle. The release builder copies both files to
`release/out/deployment/`; no npm, Vite, source-code mount or online asset
fetch occurs at container startup. It listens on container port 8443, uses the server
certificate and key mounted read-only at `/etc/rowad/tls`, and proxies `/api/`
to the private app service only under `/api/v1/`. It excludes `/internal/`,
`/actuator/` and versioned maintenance/diagnostic names, and never proxies
other `/api/` routes. Unknown `/assets/` return 404 rather than SPA HTML.
The HTML shell is no-store with same-origin CSP, nosniff, frame and referrer
headers. The CA
signing key stays on the Windows host outside every container.

The exact `/api/v1/events` location disables response buffering, compression
and caching and allows a 90-second read interval for the backend's roughly
20-second heartbeat. `production.conf` carries the same SSE settings. The
client retries SSE and, after two failed stream attempts, polls only mounted
authorized views every 15 seconds until a `ready` event restores streaming.
Polling requests carry background activity and do not extend human idle time.
