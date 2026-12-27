"""Small synthetic payloads. Real APK signature and manifest are checked after assembly."""
from io import BytesIO
import unittest
from zipfile import ZipFile

if __package__:
    from . import verify_apk
else:
    import verify_apk


class PackageTests(unittest.TestCase):
    app_id = "dev.kitsunemask.manager"
    version = "31.1-kitsune.test"

    def payload(self, remove=None, wrong_cpu=None, stale=None, code=31100):
        data = BytesIO()
        with ZipFile(data, "w") as archive:
            archive.comment = f"version={self.version}\nversionCode={code}\n".encode()
            for abi, (bits, machine) in verify_apk.ELF_ABIS.items():
                for lib in verify_apk.LIBS:
                    name = f"lib/{abi}/lib{lib}.so"
                    if remove == name:
                        continue
                    cpu = 3 if wrong_cpu == name else machine
                    header = b"\x7fELF" + bytes([bits, 1]) + bytes(12) + cpu.to_bytes(2, "little")
                    labels = b""
                    if lib == "magisk":
                        package = "com.topjohnwu.magisk" if abi == stale else self.app_id
                        labels = f"{package}\0{self.version}".encode()
                    archive.writestr(name, header + labels)
        return data

    def check(self, **args):
        verify_apk.check_payload(self.payload(**args), self.app_id, self.version, "31100", verify_apk.ABIS)

    def test_complete(self):
        self.check()

    def test_missing_native_certificate(self):
        with self.assertRaisesRegex(ValueError, "Сертификат APK"):
            verify_apk.check_payload(self.payload(), self.app_id, self.version, "31100",
                                     verify_apk.ABIS, b"wrong certificate")

    def test_missing_component(self):
        with self.assertRaisesRegex(ValueError, "libinit-ld.so"):
            self.check(remove="lib/x86/libinit-ld.so")

    def test_wrong_cpu_under_valid_directory(self):
        with self.assertRaisesRegex(ValueError, "архитектура"):
            self.check(wrong_cpu="lib/arm64-v8a/libbusybox.so")

    def test_stale_manager_identity(self):
        with self.assertRaisesRegex(ValueError, "x86_64"):
            self.check(stale="x86_64")

    def test_mixed_versions(self):
        with self.assertRaisesRegex(ValueError, "Версия"):
            self.check(code=27001)
