#!/usr/bin/env python3
"""Build the native library from the same immutable revision as the JVM snapshot."""
import argparse
import hashlib
import platform
import shutil
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path


REPOSITORY = "https://github.com/starlit-tv/starlit-engine.git"
ROOT = Path(__file__).resolve().parents[1]
VENDOR = ROOT / "vendor" / "starlit-engine"
JVM_SOURCE = Path("platform/jvm/src/main/kotlin")


def run(*args, cwd=None):
    subprocess.run([str(x) for x in args], cwd=cwd, check=True)


def git_text(source, *args):
    return subprocess.check_output(["git", "-C", str(source), *args], text=True).strip()


def pinned_revision():
    revision = (VENDOR / "REVISION").read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Starlit Engine revision must be an exact Git commit")
    return revision


def checkout_source(directory, revision):
    if not directory.exists():
        directory.mkdir(parents=True)
        run("git", "init", cwd=directory)
        run("git", "config", "core.autocrlf", "false", cwd=directory)
        run("git", "remote", "add", "origin", REPOSITORY, cwd=directory)
        run("git", "fetch", "--depth", "1", "origin", revision, cwd=directory)
        run("git", "checkout", "--detach", "FETCH_HEAD", cwd=directory)
    if (git_text(directory, "rev-parse", "HEAD") != revision
            or git_text(directory, "remote", "get-url", "origin") != REPOSITORY
            or git_text(directory, "status", "--porcelain")):
        raise RuntimeError("Starlit Engine source is not the clean pinned checkout")


def verify_snapshot(source):
    original = source / JVM_SOURCE
    copied = VENDOR / "kotlin"
    expected = {p.relative_to(original) for p in original.rglob("*.kt")}
    actual = {p.relative_to(copied) for p in copied.rglob("*.kt")}
    if not expected or actual != expected:
        raise RuntimeError("Starlit Engine JVM snapshot has missing or extra Kotlin files")
    for relative in expected:
        if (original / relative).read_text(encoding="utf-8") != (copied / relative).read_text(encoding="utf-8"):
            raise RuntimeError(f"Starlit Engine JVM snapshot differs: {relative}")
    for name in ("LICENSE", "THIRD_PARTY_NOTICES.md"):
        if (source / name).read_text(encoding="utf-8") != (VENDOR / name).read_text(encoding="utf-8"):
            raise RuntimeError(f"Starlit Engine licensing snapshot differs: {name}")


def apple_thread_flags(arch):
    """Probe the actual deployment-target SDK; Xcode 16 needs experimental libc++."""
    probe = """
#include <thread>
#include <stop_token>
int main() {
    std::jthread worker([](std::stop_token token) {
        std::stop_callback callback(token, [] {});
    });
    worker.request_stop();
}
"""
    with tempfile.TemporaryDirectory(prefix="starlit-apple-probe-") as temp:
        command = ["xcrun", "clang++", "-std=c++20", "-arch", arch,
                   "-mmacosx-version-min=11.0", "-x", "c++", "-", "-o", str(Path(temp) / "probe")]
        for flags in ([], ["-fexperimental-library"]):
            result = subprocess.run(command + flags, input=probe, text=True, capture_output=True)
            if result.returncode == 0:
                return flags
        raise RuntimeError("The selected Apple SDK lacks working C++20 cancellation support:\n" + result.stderr)


def build_native(source, build, workers, arch):
    args = ["cmake", "-S", source, "-B", build,
            "-DNUVIO_ENGINE_BUILD_SHARED=ON", "-DNUVIO_ENGINE_ENABLE_LIBTORRENT=ON",
            "-DNUVIO_ENGINE_BUILD_TESTS=ON", "-DOPENSSL_USE_STATIC_LIBS=TRUE",
            "-DCMAKE_POSITION_INDEPENDENT_CODE=ON"]
    windows = sys.platform == "win32"
    if windows:
        openssl = Path(os.environ.get("OPENSSL_ROOT_DIR", str(Path(os.environ["ProgramFiles"]) / "OpenSSL")))
        if not (openssl / "include/openssl/ssl.h").is_file():
            raise RuntimeError("Windows OpenSSL SDK is missing; set OPENSSL_ROOT_DIR")
        args += ["-G", "Visual Studio 17 2022", "-A", "x64", f"-DOPENSSL_ROOT_DIR={openssl}"]
        library = build / "Release/nuvio_engine.dll"
    elif sys.platform == "linux":
        args += ["-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release"]
        library = build / "libnuvio_engine.so"
    elif sys.platform == "darwin":
        openssl = Path(os.environ.get("OPENSSL_ROOT_DIR", "/opt/homebrew/opt/openssl@3" if arch == "arm64" else "/usr/local/opt/openssl@3"))
        if not (openssl / "lib/libcrypto.a").is_file():
            raise RuntimeError("Install OpenSSL 3 for the selected macOS architecture or set OPENSSL_ROOT_DIR")
        native_arch = "x86_64" if arch == "x64" else arch
        flags = apple_thread_flags(native_arch)
        args += ["-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_OSX_DEPLOYMENT_TARGET=11.0",
                 "-DCMAKE_OSX_ARCHITECTURES=" + native_arch, f"-DOPENSSL_ROOT_DIR={openssl}",
                 "-DCMAKE_CXX_FLAGS=" + " ".join(flags),
                 "-DCMAKE_SHARED_LINKER_FLAGS=-framework CoreFoundation"]
        library = build / "libnuvio_engine.dylib"
    else:
        raise RuntimeError("Unsupported desktop platform")
    run(*args)
    run("cmake", "--build", build, "--config", "Release", "--target", "nuvio_engine_c_api_smoke", "--parallel", workers)
    env = os.environ.copy()
    env["PATH"] = str(library.parent) + os.pathsep + env.get("PATH", "")
    subprocess.run(["ctest", "--test-dir", str(build), "-C", "Release", "-R", "^nuvio_engine_c_api_smoke$", "--output-on-failure", "--no-tests=error"], env=env, check=True)
    if not library.is_file() or library.stat().st_size == 0:
        raise RuntimeError("Starlit Engine native library was not built")
    return library.resolve()


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def platform_name(arch):
    name = {"win32": "windows", "linux": "linux", "darwin": "macos"}.get(sys.platform)
    if name is None or (name != "macos" and arch != "x64"):
        raise RuntimeError("Unsupported desktop target")
    return f"{name}-{arch}"


def openssl_notice(arch):
    if sys.platform == "linux":
        candidates = [Path("/usr/share/doc/libssl-dev/copyright")]
    else:
        default = (Path(os.environ["ProgramFiles"]) / "OpenSSL" if sys.platform == "win32"
                   else Path("/opt/homebrew/opt/openssl@3" if arch == "arm64" else "/usr/local/opt/openssl@3"))
        root = Path(os.environ.get("OPENSSL_ROOT_DIR", str(default)))
        candidates = [root / name for name in ("LICENSE.txt", "LICENSE", "LICENSE.md", "license.txt",
                      "share/doc/openssl/LICENSE.txt", "share/doc/openssl@3/LICENSE.txt")]
    return next((p for p in candidates if p.is_file()), None)


def stage_resources(source, build, library, destination, revision, arch):
    target = destination / "starlit-engine" / platform_name(arch)
    target.mkdir(parents=True, exist_ok=True)
    # CMake creates versioned symlinks on Unix; package the actual bytes under the loader's stable name.
    binary = target / ({"win32": "nuvio_engine.dll", "linux": "libnuvio_engine.so", "darwin": "libnuvio_engine.dylib"}[sys.platform])
    shutil.copyfile(library, binary)
    if sys.platform == "darwin":
        run("install_name_tool", "-id", "@rpath/libnuvio_engine.dylib", binary)
        identity = os.environ.get("NUVIO_MACOS_SIGNING_IDENTITY", "-")
        sign = ["codesign", "--force", "--sign", identity]
        if identity != "-":
            sign += ["--options", "runtime", "--timestamp"]
        run(*sign, binary)
        run("codesign", "--verify", "--strict", binary)
    licenses = target / "licenses"
    licenses.mkdir(exist_ok=True)
    deps = build / "_deps"
    notices = {"STARLIT-ENGINE-LICENSE.txt": source / "LICENSE",
               "THIRD_PARTY_NOTICES.md": source / "THIRD_PARTY_NOTICES.md",
               "LIBTORRENT-LICENSE.txt": deps / "nuvio_libtorrent-src/LICENSE",
               "LIBTORRENT-COPYING.txt": deps / "nuvio_libtorrent-src/COPYING",
               "TRY_SIGNAL-LICENSE.txt": deps / "nuvio_libtorrent-src/deps/try_signal/LICENSE",
               "BOOST-LICENSE-1.0.txt": deps / "nuvio_boost-src/LICENSE_1_0.txt",
               "OPENSSL-NOTICE.txt": openssl_notice(arch)}
    for name, notice in notices.items():
        if notice is None or not notice.is_file():
            raise RuntimeError(f"Missing required distribution notice: {name}")
        shutil.copyfile(notice, licenses / name)
    (target / "REVISION").write_text(revision + "\n", encoding="ascii")
    (target / "SHA256").write_text(digest(binary) + "\n", encoding="ascii")
    print(f"Staged {platform_name(arch)} engine {revision} with licensing and SHA-256")


def verify_resources(destination, revision, arch):
    target = destination / "starlit-engine" / platform_name(arch)
    filename = {"win32": "nuvio_engine.dll", "linux": "libnuvio_engine.so", "darwin": "libnuvio_engine.dylib"}[sys.platform]
    if (target / "REVISION").read_text(encoding="ascii").strip() != revision:
        raise RuntimeError("Staged native engine revision mismatch")
    if (target / "SHA256").read_text(encoding="ascii").strip() != digest(target / filename):
        raise RuntimeError("Staged native engine checksum mismatch")
    for name in ("STARLIT-ENGINE-LICENSE.txt", "THIRD_PARTY_NOTICES.md", "LIBTORRENT-LICENSE.txt",
                 "LIBTORRENT-COPYING.txt", "TRY_SIGNAL-LICENSE.txt", "BOOST-LICENSE-1.0.txt", "OPENSSL-NOTICE.txt"):
        if not (target / "licenses" / name).is_file() or (target / "licenses" / name).stat().st_size == 0:
            raise RuntimeError(f"Missing packaged notice: {name}")
    print(f"Verified staged native engine: {target}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-dir", type=Path, default=ROOT / "build/starlit-engine")
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--arch", choices=("x64", "arm64"), default="arm64" if platform.machine().lower() in ("arm64", "aarch64") else "x64")
    parser.add_argument("--stage-resources", type=Path)
    parser.add_argument("--verify-resources", type=Path)
    args = parser.parse_args()
    if not 1 <= args.workers <= 8:
        parser.error("workers must be between 1 and 8")
    revision = pinned_revision()
    if args.verify_resources:
        verify_resources(args.verify_resources, revision, args.arch)
        return
    directory = args.build_dir.resolve() / revision
    source = directory / "source"
    checkout_source(source, revision)
    verify_snapshot(source)
    print(f"Verified Starlit Engine JVM binding at {revision}", flush=True)
    if not args.verify_only:
        native_dir = directory / ("native-" + args.arch if sys.platform == "darwin" else "native")
        library = build_native(source, native_dir, args.workers, args.arch)
        print(f"STARLIT_ENGINE_TEST_LIBRARY={library}")
        if args.stage_resources:
            stage_resources(source, native_dir, library, args.stage_resources, revision, args.arch)
            verify_resources(args.stage_resources, revision, args.arch)


if __name__ == "__main__":
    main()
