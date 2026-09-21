# Deployment boundary

This folder will contain the reviewed production Compose definition, reverse
proxy configuration, Windows operator scripts and safe configuration templates.
Instruction 02.01 creates the layout only. No production container is defined or
started here, and no unverified host setting is silently applied.

Production design rules from the KB:

- One authenticated HTTPS web entry on the reserved private LAN address.
- No PostgreSQL, backend, diagnostic or Docker-management port published to LAN.
- Digest-pinned Linux/amd64 images delivered in an offline release bundle.
- Real secrets remain outside this repository under protected host storage.
- The external `rowad_pgdata` Linux Docker volume is never a disposable test
  target and is not represented by a Windows Desktop bind mount.

See `docs/network-plan.txt`, `docs/host-check.txt` and `docs/release-gate.txt`
before any host-specific deployment.

