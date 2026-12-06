"""Package inspection rejects omissions, tampering and obsolete torrent engines."""
import hashlib
import importlib.util
import tempfile
import unittest
from unittest.mock import patch
import subprocess
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("package_verify", Path(__file__).with_name("verify-installed-starlit-engine.py"))
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)
BUILD_SPEC = importlib.util.spec_from_file_location("engine_build", Path(__file__).with_name("prepare-starlit-engine.py"))
BUILD = importlib.util.module_from_spec(BUILD_SPEC)
BUILD_SPEC.loader.exec_module(BUILD)
PLAYER_SPEC = importlib.util.spec_from_file_location("player_runtime_verify", Path(__file__).with_name("verify-macos-player-runtime.py"))
PLAYER = importlib.util.module_from_spec(PLAYER_SPEC)
PLAYER_SPEC.loader.exec_module(PLAYER)
REVISION = "a" * 40
PLATFORM = "linux-x64"
PREFIX = "starlit-engine/linux-x64/"
BINARY = PREFIX + "libnuvio_engine.so"


class PackageVerifierTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="starlit-package-check-")
        self.root = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)
        data = b"synthetic native library"
        self.entries = {BINARY: data, PREFIX + "SHA256": hashlib.sha256(data).hexdigest(),
                        PREFIX + "REVISION": REVISION, "starlit-engine/PINNED_REVISION": REVISION}
        self.entries.update({PREFIX + "licenses/" + name: "notice" for name in VERIFY.NOTICES})

    def write(self, name="application.jar"):
        with zipfile.ZipFile(self.root / name, "w") as jar:
            for key, value in self.entries.items():
                jar.writestr(key, value)

    def test_valid_package(self):
        self.write()
        VERIFY.verify(self.root, PLATFORM, REVISION)

    def test_invalid_packages(self):
        for entry, value in ((BINARY, b"corrupt"), (PREFIX + "REVISION", "b" * 40),
                             (PREFIX + "licenses/OPENSSL-NOTICE.txt", ""),
                             ("torrserver/legacy", b"obsolete")):
            with self.subTest(entry=entry):
                original = self.entries.copy()
                self.entries[entry] = value
                self.write()
                with self.assertRaises(ValueError):
                    VERIFY.verify(self.root, PLATFORM, REVISION)
                self.entries = original

    def test_missing_and_duplicate_engine(self):
        binary = self.entries.pop(BINARY)
        self.write()
        with self.assertRaises(ValueError):
            VERIFY.verify(self.root, PLATFORM, REVISION)
        self.entries[BINARY] = binary
        self.write()
        self.write("duplicate.jar")
        with self.assertRaises(ValueError):
            VERIFY.verify(self.root, PLATFORM, REVISION)

    def test_signed_payload_survives_packaging(self):
        for platform in ("macos-x64", "macos-arm64"):
            with self.subTest(platform=platform):
                prefix = f"starlit-engine/{platform}/"
                binary = prefix + "libnuvio_engine.dylib.payload"
                original = self.entries.copy()
                self.entries = {key.replace(PREFIX, prefix): value for key, value in original.items()}
                self.entries[binary] = self.entries.pop(prefix + "libnuvio_engine.so")
                self.write()
                with patch.object(VERIFY, "verify_macos_signature") as signature:
                    VERIFY.verify(self.root, platform, REVISION)
                    signature.assert_called_once()
                    self.entries[binary] = b"changed by packaging"
                    self.write()
                    with self.assertRaisesRegex(ValueError, "checksum mismatch"):
                        VERIFY.verify(self.root, platform, REVISION)
                    self.assertEqual(1, signature.call_count)
                    self.entries[binary] = original[BINARY]
                    self.entries[prefix + "libnuvio_engine.dylib"] = original[BINARY]
                    self.write()
                    with self.assertRaisesRegex(ValueError, "Unprotected macOS engine"):
                        VERIFY.verify(self.root, platform, REVISION)
                    self.entries.pop(prefix + "libnuvio_engine.dylib")
                    self.write()
                    signature.side_effect = subprocess.CalledProcessError(1, "codesign")
                    with self.assertRaises(subprocess.CalledProcessError):
                        VERIFY.verify(self.root, platform, REVISION)
                self.entries = original

    def test_codesign_checks_extracted_bytes(self):
        self.write()

        def verify_command(command, *, check):
            self.assertEqual(["/usr/bin/codesign", "--verify", "--strict"], command[:3])
            self.assertTrue(check)
            self.assertEqual(self.entries[BINARY], Path(command[3]).read_bytes())
            self.assertEqual("libnuvio_engine.dylib", Path(command[3]).name)

        with zipfile.ZipFile(self.root / "application.jar") as jar:
            with patch.object(VERIFY.subprocess, "run", side_effect=verify_command) as run:
                VERIFY.verify_macos_signature(jar, BINARY)
                run.assert_called_once()


class AppleSdkProbeTest(unittest.TestCase):
    def test_native_sdk_needs_no_experimental_flags(self):
        with patch.object(BUILD.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
            self.assertEqual([], BUILD.apple_thread_flags("arm64"))
            self.assertEqual(1, run.call_count)

    def test_older_sdk_uses_verified_experimental_flags(self):
        with patch.object(BUILD.subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 1, stderr="missing stop_token"),
            subprocess.CompletedProcess([], 0),
        ]) as run:
            self.assertEqual(["-fexperimental-library"], BUILD.apple_thread_flags("x86_64"))
            self.assertIn("-fexperimental-library", run.call_args.args[0])
            self.assertIn("-mmacosx-version-min=11.0", run.call_args.args[0])

    def test_broken_sdk_fails_closed(self):
        with patch.object(BUILD.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, stderr="unsupported")):
            with self.assertRaisesRegex(RuntimeError, "lacks working C\+\+20"):
                BUILD.apple_thread_flags("arm64")


class MacosPlayerRuntimeVerifierTest(unittest.TestCase):
    def test_pinned_binary_accepts_only_matching_lfs_content(self):
        data = b"synthetic player dylib"
        pointer = (f"version https://git-lfs.github.com/spec/v1\noid sha256:{hashlib.sha256(data).hexdigest()}\nsize {len(data)}\n").encode("ascii")
        with tempfile.TemporaryDirectory(prefix="starlit-player-check-") as temp:
            path = Path(temp) / "libmpv.2.dylib"
            path.write_bytes(data)
            PLAYER.verify_file(path, pointer)
            for invalid in (pointer, b"!" * len(data), b""):
                with self.subTest(data=invalid):
                    path.write_bytes(invalid)
                    with self.assertRaises(ValueError):
                        PLAYER.verify_file(path, pointer)
            path.write_bytes(data)
            with self.assertRaises(ValueError):
                PLAYER.verify_file(path, b"not an LFS pointer")


if __name__ == "__main__":
    unittest.main()
