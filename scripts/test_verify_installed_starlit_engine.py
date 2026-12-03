"""Package inspection rejects omissions, tampering and obsolete torrent engines."""
import hashlib
import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("package_verify", Path(__file__).with_name("verify-installed-starlit-engine.py"))
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)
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


if __name__ == "__main__":
    unittest.main()
