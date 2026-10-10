# Protected production Compose validation

Instruction 119 adds a read-only acceptance gate. Run from the repository or an
approved bundle's inventory root using PowerShell 7.3 or later under the hosting
identity:

```powershell
pwsh -NoProfile -File .\deployment\scripts\validate-production-compose.ps1
```

The default `FINAL_PROTECTED` scope requires these protected active files:

- `C:\RowadData\config\release\compose.yaml`
- `C:\RowadData\config\release\production.env`
- `C:\RowadData\config\setup.config.json`

Only exit **0 / VALIDATED** means every check passed. Exit **2 / REJECTED**
includes missing prerequisites and skipped dependent checks. This is a
configuration and loaded-image gate; application health, LAN/TLS reachability,
database recovery and backup/restore acceptance remain separate tests.

To inspect the unactivated preparation from instruction 116:

```powershell
pwsh -NoProfile -File .\deployment\scripts\validate-production-compose.ps1 `
  -PreparedConfiguration
```

That scope uses the canonical repository Compose file and protected
`config\production-preparation` inputs. Its result is explicitly
`PREPARED_PROTECTED` and cannot certify the active final configuration. Neither
mode copies, reconciles or activates configuration, starts services, loads
images, creates database volumes, issues certificates or changes permissions.

## Checks

The validator requires protected ACLs, local paths without reparse points,
explicit interpolation keys and canonical host paths. All bind sources must
exist with the right type, including the server certificate and private key.
The external local Linux database volume `rowad_pgdata` must already exist;
the guarded installation procedure owns its creation. Do not create an empty
volume just to pass this gate on an existing installation.

App/web references require concrete SHA-256 digests. Independent approval of
the final release manifest, the bundle's existing verification contract,
byte-identical approved Compose, all four loaded image IDs and Linux/amd64
image/engine/service platforms are checked. Tags or historical developer images
cannot satisfy approval. Placeholder, missing and conflicting setup fields fail.

Compose first runs `config --no-env-resolution --quiet`. Its normalized schema
then passes instruction 117's user, capability, read-only root, mount, network,
resource, logging and initializer checks. The effective merged environment is
resolved privately and must exactly match the protected production settings and
credentials. Both Spring and Compose development profiles are rejected, as are
unexpected effective application environment overrides. TLS checks verify the
protected certificate/key and issuance identity through instruction 116's helper.

## Evidence privacy

Child stdout and stderr are redirected into memory. Failed-child output and
stderr are discarded; exceptions and raw Docker diagnostics are never serialized.
Resolved environment values are compared in memory and never printed or saved.
Inherited `ROWAD_*`, `SPRING_*`, `COMPOSE_*` and `DOCKER_DEFAULT_PLATFORM` shell
variables are removed from child environments so protected input remains
authoritative. Setup's quiet Compose check uses the same private process helper.

The optional `-EvidencePath <new-file>` saves only allowlisted check names,
fixed failure codes, timestamps, scope and privacy flags. Existing evidence files
are not overwritten. It contains no resolved configuration, child diagnostics,
secret values or secret-file hashes. Avoid recording raw `docker compose config`
or `config --environment` output as evidence.

## Current host and regression coverage

The actual final and prepared runs are both **REJECTED**; see
[final evidence](evidence/119-final-protected-compose.json) and
[prepared evidence](evidence/119-prepared-protected-compose.json). Active final
files are absent. Preparation still lacks approved app/web identities, final
release/manager fields and TLS material. The production database volume is also
absent. No production services were started to generate this evidence.

`tests/release/production-compose-validation.Tests.ps1` uses protected disposable
NTFS fixtures, generated disposable credentials/certificates and simulated Docker
records. It proves a complete candidate passes and exercises rejection of missing
mounts/digests/volumes, placeholders, development profiles and unsupported
platforms, plus raw diagnostic and secret redaction. It also checks a real child
process's output suppression and inherited environment isolation.

With `-WithRealCompose`, the suite additionally runs actual Docker Compose quiet,
schema and full environment resolution on those disposable inputs, including the
complete validator with simulated approval/image/volume records. It creates no
containers or volumes. Those passes qualify the validator, not this host's
unfinished final production configuration.

The setup regression fixture directs run/status output into the existing marked
disposable test tree and verifies that host setup status stays unchanged.
See [the verification record](evidence/119-production-compose-validation.txt)
for the full test results and host prerequisites.
