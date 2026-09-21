# ROWAD 01.03 disposable Linux-container test

This project is only for the host feasibility test. It never references or removes
the production `rowad_pgdata` volume.

Named disposable resources:

- Compose project `rowad-host-smoke-0103`
- containers `rowad-host-smoke-0103-db` and `rowad-host-smoke-0103-http`
- volume `rowad_host_smoke_0103_pgtest`
- internal database network `rowad_host_smoke_0103_dbnet`
- HTTP probe network `rowad_host_smoke_0103_httpnet`
- host TCP port `18080`
- optional firewall rule `ROWAD-01.03-Disposable-HTTP-18080`

Both images are pinned to Linux/amd64 child-manifest digests. The PostgreSQL image
is the 17.11-bookworm baseline. Nginx 1.28.0-alpine is selected only as this
disposable HTTP probe; it is not the production Nginx/base-image decision.

## Preconditions

1. Clear and record the supported-platform decision in `docs/host-check.txt`.
2. Verify modern WSL, Docker Desktop/Engine and Compose.
3. Load both digest-pinned images from the connected-build bundle. The host test
   deliberately refuses to pull missing images.
4. Confirm the Windows network is the approved Private LAN before optionally
   opening the narrowly scoped LocalSubnet firewall rule.

## Run and retain evidence

From this directory on the target host:

```powershell
.\run-host-test.ps1 -OpenPrivateLanFirewall
```

This leaves the containers and test volume running so the second-PC test can be
performed. It writes host evidence under `docs/evidence` and prints candidate LAN
URLs.

Copy `lan-client-test.ps1` to a different PC on the same LAN and run:

```powershell
.\lan-client-test.ps1 -HostAddress 192.0.2.10
```

Replace the example address with the actual host address. Copy the resulting LAN
evidence file back to `docs/evidence` without changing its contents.

Only after both evidence files contain their PASS markers, clean up from the host:

```powershell
.\cleanup-test.ps1 `
  -HostEvidencePath ..\..\docs\evidence\01.03-host-runtime-evidence.txt `
  -LanEvidencePath ..\..\docs\evidence\01.03-lan-client-evidence.txt `
  -RemovePrivateLanFirewall
```

The cleanup script is scoped to the named Compose project/resources, refuses to
run without both evidence files, preserves evidence, and never performs a global
container/image/volume prune.
