# Desktop P2P engine

The next desktop release uses [Starlit Engine](https://github.com/starlit-tv/starlit-engine) for playback and offline torrent downloads. Both consume verified byte ranges; legacy TorrServer binaries remain test fixtures and are excluded from packaged application resources.

## Build and packaging

The engine source revision in `vendor/starlit-engine/REVISION` pins both the JVM binding and native library. With Python 3.11+, CMake, Git, an OpenSSL development SDK, and the platform C++ build tools installed, run:

```sh
python -B scripts/prepare-starlit-engine.py --stage-resources build/starlit-engine/resources
```

Windows uses Visual Studio 2022 x64. Linux uses Ninja and the system OpenSSL development package. macOS uses Ninja, Xcode and architecture-matched OpenSSL 3. The native build probes C++20 cancellation support and enables Xcode 16’s libc++ feature flag only if needed; `scripts/build-macos-release-dmgs.sh` stages each architecture before packaging. The resource checksum is computed after macOS signing. macOS packages retain the signed bytes in a `.dylib.payload` JAR resource so Compose cannot re-sign the library after hashing; the loader restores its native filename only after verifying the SHA-256. For Developer ID builds, export `NUVIO_MACOS_SIGNING_IDENTITY` with the app's signing identity before staging the native engine. The package task verifies the native signature and rejects a different signing identity. The mounted DMG check verifies the extracted payload's signature and checksum again. Set `OPENSSL_ROOT_DIR` for a non-default SDK path. The app JAR rejects legacy runtime entries and verifies the bundled native revision and SHA-256. The runtime verifies both before loading the library. Source and third-party notices accompany each platform binary. CI builds the Linux native library once for all four package formats. It inspects the installed Windows app, extracted Linux packages (and the Flatpak app image), and mounted macOS DMGs for the pinned native library. macOS CI covers both Intel and Apple Silicon without production signing credentials. Before building, each macOS worker materializes the matching Git LFS player runtime and checks every library against the committed size and SHA-256. A bounded in-process Kotlin compiler heap avoids running two competing compiler JVMs. Worker simulations exercise episode selection and route retirement, same-torrent serialization and cancellation, and byte-exact download resumption through a replacement URL.

## Playback and downloads

Playback keeps a single selected file route in an isolated leased cache generation. Memory-only and disk modes, user upload preferences, profiles and cache limits are forwarded to the native engine. Downloads use separate leased sessions with a maximum of five live engines; disk and memory allowances and peer caps are divided using the existing download resource policy. Multiple requests for one infohash are serialized because the engine maintains one selected route per torrent. Different infohashes can download concurrently.

A recovered download requests a fresh tokenized URL only after revalidating the selected file identity. A mismatched legacy partial-file proof is not reused. Completed files are not changed. Closing or switching playback retires its old route, and idle retirement stops the native session. Cache cleanup deletes only a verified generation owned by this app instance. Old unmarked TorrServer cache data is deliberately preserved rather than deleted without ownership evidence.

## Live status and recovery

The native adapter keeps one immutable file list per backend. It refreshes the list when validating a warm torrent and discards it on route closure, torrent removal or engine shutdown. Progress checks still read current stream and engine counters. A busy backend skips optional download inspection while it replaces a stream.

During download recovery the adapter reads the torrent file list independently of the retired stream. The downloader checks the selected file against that list before resuming. An expired stream can no longer make an available torrent appear to be missing.

## Local fingerprinting

The active loopback route exposes a bounded `/cache` endpoint that serves only already hash-verified pieces. It does not create new peer requests or modify scheduling. Unavailable cache ranges stop opportunistic scanning; the existing player buffering and download integrity checks remain in place.
