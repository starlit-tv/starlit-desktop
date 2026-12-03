#!/usr/bin/env python3
"""Verify native engine contents inside a packaged Starlit application tree."""
import argparse
import hashlib
import re
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
FILENAMES = {
    "windows-x64": "nuvio_engine.dll",
    "linux-x64": "libnuvio_engine.so",
    "macos-x64": "libnuvio_engine.dylib",
    "macos-arm64": "libnuvio_engine.dylib",
}
NOTICES = (
    "STARLIT-ENGINE-LICENSE.txt", "THIRD_PARTY_NOTICES.md", "LIBTORRENT-LICENSE.txt",
    "LIBTORRENT-COPYING.txt", "TRY_SIGNAL-LICENSE.txt", "BOOST-LICENSE-1.0.txt",
    "OPENSSL-NOTICE.txt",
)


def verify(root, platform, revision):
    if not root.is_dir() or not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Invalid package root or pinned engine revision")
    prefix = f"starlit-engine/{platform}/"
    binary = prefix + FILENAMES[platform]
    found = []
    for path in root.rglob("*.jar"):
        with zipfile.ZipFile(path) as jar:
            entries = jar.namelist()
            if any(name.startswith("torrserver/") for name in entries):
                raise ValueError(f"Legacy torrent runtime was packaged: {path.name}")
            if binary not in entries:
                continue
            for name in ("starlit-engine/PINNED_REVISION", prefix + "REVISION"):
                if jar.read(name).decode("ascii").strip() != revision:
                    raise ValueError("Packaged engine revision mismatch")
            with jar.open(binary) as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            if digest != jar.read(prefix + "SHA256").decode("ascii").strip():
                raise ValueError("Packaged engine checksum mismatch")
            for notice in NOTICES:
                if jar.getinfo(prefix + "licenses/" + notice).file_size <= 0:
                    raise ValueError(f"Empty packaged engine notice: {notice}")
            found.append(path)
    if len(found) != 1:
        raise ValueError(f"Expected exactly one packaged native engine, found {len(found)}")
    print(f"Verified {platform} engine {revision} inside {found[0].name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("platform", choices=FILENAMES)
    args = parser.parse_args()
    verify(args.root, args.platform, (ROOT / "vendor/starlit-engine/REVISION").read_text(encoding="ascii").strip())


if __name__ == "__main__":
    main()
