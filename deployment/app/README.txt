Canonical release entry point: deployment/scripts/package-release.ps1.
See docs/packaging.md. The obsolete Dockerfile in this directory was removed.
Canonical recipe: backend/Dockerfile; deployment/scripts/build.ps1 copies it
to release/out/deployment/app.Dockerfile. Build context: release/out, after
the guarded builder produces a passing BUILD_ONLY bundle. On a connected
Linux/amd64 Docker build machine, let package-release.ps1 build the private
verified staging context and run its mandatory offline browser/PDF check.

The Dockerfile installs the exact Playwright Java 1.63.0 matching Chromium
headless shell and Linux native libraries at image build time. Production
startup performs no dependency or browser downloads. The resulting image
must be digest-pinned, exported into the offline release bundle and smoke-
tested before use. A local Linux/amd64 build is useful verification, but does
not by itself approve a production release or an offline host installation.

The parent app JVM starts at 128 MiB and is capped at 512 MiB heap. The
one-shot renderer child caps its heap at 128 MiB, while Chromium/Node/native
memory are ADDITIONAL. Measure all processes together against the KB's
1792 MiB proposed app-container ceiling under the 100-line PDF workload;
do not treat either Java heap cap as a total process/container memory limit.
The production Compose file sets init: true for child-process reaping,
non-root UID 10001, read-only application files, explicit upload/report/log
mounts plus /tmp and /dev/shm, a 1,792 MiB ceiling and dropped capabilities.
Supply the approved Chromium
sandbox/seccomp configuration if required by the verified Linux host, and
enforce/measure the complete container memory ceiling. Do not mount the
Docker socket or publish a renderer port.
