# Starlit Engine desktop migration

This document describes the native adapter qualification work, not the current release's runtime. Until cutover is verified, playback and downloads continue to use TorrServer.

## Qualify the pinned native adapter

The JVM binding under `vendor/starlit-engine` comes from the exact benchmark-qualified public engine commit in `REVISION`. It uses the application's existing Kotlin, coroutines and JNA versions. The native test builds the same source revision, with the real libtorrent backend and shared C ABI enabled. No binary from a moving branch is accepted.

On Windows, use Visual Studio 2022 C++ tools, a CMake-compatible OpenSSL SDK, Python 3, Git and JDK 21. From the repository root:

```powershell
python -B scripts/prepare-starlit-engine.py --workers 3
$revision = (Get-Content vendor/starlit-engine/REVISION -Raw).Trim()
$env:STARLIT_ENGINE_TEST_LIBRARY = (Resolve-Path "build/starlit-engine/$revision/native/Release/nuvio_engine.dll").Path
.\gradlew.bat :composeApp:desktopTest --tests '*StarlitEngineBackendTest*'
```

The native tests use a generated, private loopback torrent and check exact byte ranges, seeking, both storage modes, upload/profile settings, stream replacement and lifecycle. The P2P CI workflow runs these tests alongside existing regressions. Use the existing WebView2 build prerequisites when the desktop Gradle build requires them.

## Cutover acceptance

- Bundle the native libraries and complete license notices in the supported desktop distribution formats, including macOS build support. Pin the same engine source used for the binding and native tests.
- Connect the native adapter to both playback and offline download lifecycles. Preserve the existing verified file selection, download identity proofs, range resumption, separate cache leases and background transfer budgets. Recreate tokenized stream URLs during recovery; close each reader independently.
- Keep startup buffer policy for native loopback routes and preserve cache-only audio fingerprinting without requesting new torrent pieces or reading unverified sparse files.
- Run platform packaging, real peer tests, recovery, storage ownership, and translation checks before switching the default and removing the legacy runtime. Do not treat successful engine benchmarks as application integration proof.
