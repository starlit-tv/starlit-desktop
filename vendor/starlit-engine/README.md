# Starlit Engine JVM binding snapshot

The Kotlin binding is copied verbatim from the public [Starlit Engine](https://github.com/starlit-tv/starlit-engine) revision in `REVISION`. Its package and ABI names remain `com.nuvio.engine` and `nuvio_engine` for compatibility. See `LICENSE` and `THIRD_PARTY_NOTICES.md` for the upstream licensing and attribution.

The snapshot lets the app compile its binding using the existing Kotlin and JNA toolchain without downloading a second Gradle plugin. `scripts/prepare-starlit-engine.py` checks the snapshot against the exact Git revision before building the native library. Update the pin, wrapper and notices together; never substitute an unverified binary or a moving branch.
