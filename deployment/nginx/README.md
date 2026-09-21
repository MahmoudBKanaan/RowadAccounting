# Reverse-proxy configuration location

The future Nginx configuration will serve built static assets and same-origin
`/api/v1` and SSE over the single authenticated HTTPS entry. It will receive only
the issued server certificate/private key through a narrowly scoped read-only
mount. The CA signing key never enters a container. No proxy configuration or
certificate has been released at 02.01.

