#!/usr/bin/env python3
"""Verify every tracked macOS player dylib against its committed LFS pointer."""

import argparse
import hashlib
import re
import subprocess
from pathlib import Path


RUNTIME_ROOT = Path("composeApp/src/desktopMain/native/macos/runtime")
POINTER = re.compile(rb"version https://git-lfs.github.com/spec/v1\noid sha256:([a-f0-9]{64})\nsize ([0-9]+)\n?")


def verify_file(path, pointer):
    match = POINTER.fullmatch(pointer)
    if match is None:
        raise ValueError(f"Not a committed Git LFS pointer: {path}")
    if path.stat().st_size != int(match[2]):
        raise ValueError(f"Missing or wrong-sized LFS runtime: {path}")
    with path.open("rb") as binary:
        if hashlib.file_digest(binary, "sha256").hexdigest() != match[1].decode("ascii"):
            raise ValueError(f"Incorrect LFS runtime checksum: {path}")


def verify(arch):
    runtime = RUNTIME_ROOT / arch
    names = subprocess.check_output(["git", "ls-files", "-z", "--", runtime.as_posix()]).decode("utf-8")
    paths = [Path(name) for name in names.split("\0") if name.endswith(".dylib")]
    if runtime / "libmpv.2.dylib" not in paths:
        raise ValueError(f"No tracked player runtime for {arch}")
    if set(runtime.glob("*.dylib")) != set(paths):
        raise ValueError(f"Missing or extra runtime files for {arch}")
    for path in paths:
        pointer = subprocess.check_output(["git", "show", f"HEAD:{path.as_posix()}"])
        verify_file(path, pointer)
    print(f"Verified {len(paths)} pinned {arch} player libraries")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("arch", choices=("arm64", "x86_64"))
    verify(parser.parse_args().arch)


if __name__ == "__main__":
    main()
