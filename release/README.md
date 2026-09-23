# Offline release bundle

Build on the connected Windows build machine, then transfer the verified release
locally. Production startup must not install packages, pull images, fetch fonts
or depend on online certificate issuance.

Run `deployment/scripts/build.ps1` to refresh ignored `release/out/` only after
the guarded offline tests pass. Then run `deployment/scripts/package-release.ps1
-UseExistingBuild -ReleaseId <id>` to create an ignored development bundle under
`release/<id>/`. The packager saves pinned Linux/amd64 app, web, database and
maintenance image archives. Its v2 manifest records SHA-256 and size for every
included file. Source, lockfiles, compiler tools and offline dependency caches
are separate handover ZIPs outside the runtime images. Validate a transferred
bundle with `package-release.ps1 -VerifyOnly -BundlePath <path>` and compare its
manifest SHA-256 with the independently approved digest before setup.

Development bundles have status `DEVELOPMENT_ONLY_NOT_APPROVED`. Final mode
rejects missing backup/restore inputs and approved assets. The verified
`dev-20260923-validated-2` bundle is development-only; its manifest SHA-256 is
`7fb3d17f63ff926623b367a25f61c44e1b28b87e6b795471d35cfed9e525359a`.
It supersedes `validated-1`: the revised image archives retain their importable
tags and pinned OCI index digests.
`restore.ps1`, the operator recovery guide, completed production backup script
and approved notification sounds still block a final installable release. Section
19.02's `setup.ps1` accepts only a complete final-format bundle and a protected
local config based on `deployment/templates/setup.config.example.json`.

An image archive does not contain the database volume, uploads or the backup
repository. Live secrets, production dumps and unrelated company designs are
excluded from the distributable bundle. `release/out/` and development bundles
are build artifacts, not production installers.
