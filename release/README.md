# Offline release bundle

The future release is built on a connected build machine, then transferred and
verified locally. Production startup must not run a package install, image pull,
CDN/font fetch, online license call, or public certificate issuance.

`manifest.example.json` is a schema example, not a real release. Exact app/web/db
Linux/amd64 image digests, file checksums, migration version, local TLS material,
backup/restore tools, and acceptance evidence must be resolved before packaging.
No OCI archive or business data is committed to Git.

