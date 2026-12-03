#!/usr/bin/env python3
"""Build the native library from the same immutable revision as the JVM snapshot."""
import argparse
import os
import re
import subprocess
import sys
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


def build_native(source, build, workers):
    args = ["cmake", "-S", source, "-B", build,
            "-DNUVIO_ENGINE_BUILD_SHARED=ON", "-DNUVIO_ENGINE_ENABLE_LIBTORRENT=ON",
            "-DNUVIO_ENGINE_BUILD_TESTS=ON", "-DOPENSSL_USE_STATIC_LIBS=TRUE"]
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
    else:
        raise RuntimeError("Use the native macOS package build for Apple libraries")
    run(*args)
    run("cmake", "--build", build, "--config", "Release", "--target", "nuvio_engine_c_api_smoke", "--parallel", workers)
    env = os.environ.copy()
    env["PATH"] = str(library.parent) + os.pathsep + env.get("PATH", "")
    subprocess.run(["ctest", "--test-dir", str(build), "-C", "Release", "-R", "^nuvio_engine_c_api_smoke$", "--output-on-failure", "--no-tests=error"], env=env, check=True)
    if not library.is_file() or library.stat().st_size == 0:
        raise RuntimeError("Starlit Engine native library was not built")
    return library.resolve()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-dir", type=Path, default=ROOT / "build/starlit-engine")
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    if not 1 <= args.workers <= 8:
        parser.error("workers must be between 1 and 8")
    revision = pinned_revision()
    directory = args.build_dir.resolve() / revision
    source = directory / "source"
    checkout_source(source, revision)
    verify_snapshot(source)
    print(f"Verified Starlit Engine JVM binding at {revision}", flush=True)
    if not args.verify_only:
        print(f"STARLIT_ENGINE_TEST_LIBRARY={build_native(source, directory / 'native', args.workers)}")


if __name__ == "__main__":
    main()
