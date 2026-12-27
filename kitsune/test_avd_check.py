"""Check AVD probes and the non-executable QA payload without contacting ADB."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

if __package__:
    from .avd_check import Emulator, check
    from .qa_assets import write_fixture
else:
    from avd_check import Emulator, check
    from qa_assets import write_fixture


PACKAGE = "dev.kitsunemask.manager"
BASE_APK = "/data/app/~~test==/" + PACKAGE + "-test==/base.apk"


class FixtureDevice:
    def __init__(self, base=None):
        self.base = base
        self.replies = {
            "getprop ro.kernel.qemu": "1",
            "getprop ro.boot.qemu": "",
            "getprop sys.boot_completed": "1",
            "getprop ro.build.version.sdk": "36",
            "getprop ro.product.cpu.abi": "x86_64",
            "getenforce": "Enforcing",
            "pm list packages " + PACKAGE: "package:" + PACKAGE if base else "",
            "pm path " + PACKAGE: "package:" + BASE_APK,
            "command -v magisk || true": "",
            "pidof magiskd || true": "",
        }

    def start_core(self):
        self.replies.update({
            "command -v magisk || true": "/sbin/magisk",
            "pidof magiskd || true": "231",
            "magisk -v": "test:M:R",
            "magisk -V": "31100",
        })

    def shell(self, command):
        prefix = "PATH=$PATH:/debug_ramdisk:/sbin; "
        return self.replies[command[len(prefix):] if command.startswith(prefix) else command]

    def read(self, *args):
        if args != ("exec-out", "cat", BASE_APK):
            raise AssertionError(args)
        return self.base


class EmulatorTests(unittest.TestCase):
    def setUp(self):
        dest = tempfile.TemporaryDirectory()
        self.addCleanup(dest.cleanup)
        self.apk = Path(dest.name) / "manager.apk"
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.comment = b"version=test\nversionCode=31100\n"
            archive.writestr("marker", b"fixture")
        self.device = FixtureDevice(self.apk.read_bytes())

    def test_require_named_emulator(self):
        for serial in ("", "usb", "emulator-1", "localhost:5555", "emulator-66000"):
            with self.subTest(serial=serial), self.assertRaises(ValueError):
                Emulator(serial, 5037)
        self.assertEqual(Emulator("emulator-5554", 5037).command,
                         ["adb", "-P", "5037", "-s", "emulator-5554"])
        with self.assertRaises(ValueError):
            Emulator("emulator-5554", 0)

    @patch("time.sleep")
    @patch("subprocess.check_output")
    def test_short_transport_retry_keeps_target_and_rejects_failure(self, run, sleep):
        device = Emulator("emulator-5554", 5243)
        dropped = subprocess.CalledProcessError(255, "adb")
        run.side_effect = [dropped, b"1\n"]
        self.assertEqual(device.shell("getprop ro.kernel.qemu"), "1")
        self.assertEqual(run.call_args_list[0], run.call_args_list[1])
        sleep.assert_called_once_with(1)
        for code, attempts in ((255, 3), (1, 1)):
            run.reset_mock()
            run.side_effect = subprocess.CalledProcessError(code, "adb")
            with self.assertRaises(subprocess.CalledProcessError):
                device.shell("getenforce")
            self.assertEqual(run.call_count, attempts)

    def test_require_booted_emulator_and_enforcing(self):
        for key in ("getprop ro.kernel.qemu", "getprop sys.boot_completed", "getenforce"):
            device = FixtureDevice()
            device.replies[key] = "0"
            with self.subTest(key=key), self.assertRaises(ValueError):
                check(device, "stock")

    def test_stock_requires_package_and_service_absence(self):
        self.assertEqual(check(FixtureDevice(), "stock")["state"], "stock")
        for key in ("pidof magiskd || true", "command -v magisk || true",
                    "pm list packages " + PACKAGE):
            device = FixtureDevice()
            device.replies[key] = "unexpected"
            with self.subTest(key=key), self.assertRaises(ValueError):
                check(device, "stock")
        with self.assertRaises(ValueError):
            check(self.device, "stock")

    def test_manager_requires_exact_binary_and_no_service(self):
        self.assertEqual(check(self.device, "manager", self.apk)["api"], 36)
        with self.assertRaises(ValueError):
            check(FixtureDevice(b"wrong"), "manager", self.apk)
        self.device.start_core()
        with self.assertRaises(ValueError):
            check(self.device, "manager", self.apk)

    def test_unexpected_package_path(self):
        for path in ("/data/app/../base.apk", "/data/app/wrong/base.apk\npackage:/split.apk",
                     "/data/app/x;term/base.apk"):
            self.device.replies["pm path " + PACKAGE] = "package:" + path
            with self.subTest(path=path), self.assertRaises(ValueError):
                check(self.device, "manager", self.apk)

    def test_active_requires_correct_service_and_build(self):
        with self.assertRaises(ValueError):
            check(self.device, "active", self.apk)
        self.device.start_core()
        self.assertEqual(check(self.device, "active", self.apk)["code"], 31100)
        for key, value in (("magisk -v", "old:M:R"), ("magisk -V", "31000"),
                           ("pidof magiskd || true", "error")):
            self.device.start_core()
            self.device.replies[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                check(self.device, "active", self.apk)

    def test_qa_zip_has_only_regular_text_files_and_no_scripts(self):
        for skip in (False, True):
            a = self.apk.with_name(f"qa-{skip}.zip")
            b = self.apk.with_name(f"copy-{skip}.zip")
            write_fixture(a, skip)
            write_fixture(b, skip)
            self.assertEqual(a.read_bytes(), b.read_bytes())
            with self.assertRaises(FileExistsError):
                write_fixture(a, skip)
            with zipfile.ZipFile(a) as archive:
                self.assertEqual("skip_mount" in archive.namelist(), skip)
                self.assertEqual(archive.read("system/fonts/kitsune-order.txt"), b"upstream\n")
                self.assertEqual(archive.read("root/system/fonts/kitsune-qa.txt"), b"kitsune\n")
                for entry in archive.infolist():
                    self.assertEqual(entry.external_attr >> 16, 0o100644)
                    self.assertRegex(entry.filename, r"^(?:module\.prop|skip_mount|(?:root/)?system/"
                                                     r"fonts/kitsune-[a-z]+\.(?:txt|unsupported))$")
                    self.assertTrue(archive.read(entry).isascii())


if __name__ == "__main__":
    unittest.main()
