"""Verify package session safeguards with synthetic responses and no Android device."""
from contextlib import redirect_stderr
from hashlib import sha256
from io import StringIO
import json
from pathlib import Path
import ssl
import subprocess
import unittest
from unittest.mock import patch

if __package__:
    from . import package_access
else:
    import package_access


SERIAL = "ANDROID_TEST"
TARGET = ["adb", "-H", "127.0.0.1", "-P", "5244", "-t", "29"]
APK = "/data/app/~~Abc-1==/dev.kitsunemask.manager-A_b9==/base.apk"
CONTENT = b"synthetic installed package"
CERT = b"synthetic signing certificate"


class PackageAccessTest(unittest.TestCase):
    def setUp(self):
        def mock(patcher):
            self.addCleanup(patcher.stop)
            return patcher.start()

        mock(patch("subprocess.Popen", side_effect=AssertionError("Unexpected subprocess")))
        mock(patch("socket.create_connection", side_effect=AssertionError("Unexpected socket")))
        self.select = mock(patch.object(package_access, "transport_id", return_value=29))
        self.read = mock(patch("subprocess.check_output", side_effect=self.reply))
        self.start = mock(patch("subprocess.run"))
        mock(patch.object(Path, "read_text", return_value=json.dumps({
            "certificate_sha256": sha256(CERT).hexdigest(),
        })))
        self.state = "device"
        self.serial = SERIAL
        self.uid = "2000"
        self.profile = "0"
        self.paths = ["package:" + APK] * 2
        self.digest = sha256(CONTENT).hexdigest()
        self.certificate = CERT
        self.verified = False
        self.local = None

    def reply(self, command, **kwargs):
        if command[0] == "apksigner":
            # Keep the real certificate comparison, mock only the tool's output.
            self.assertEqual(Path(command[-1]), self.local)
            self.assertEqual(self.local.read_bytes(), CONTENT)
            self.verified = True
            return ("Verified using v2 scheme (APK Signature Scheme v2): true\n"
                    "Number of signers: 1\n" + ssl.DER_cert_to_PEM_cert(self.certificate))

        self.assertEqual(command[:7], TARGET)
        self.assertEqual(kwargs["stdin"], subprocess.DEVNULL)
        self.assertGreater(kwargs["timeout"], 0)
        args = command[7:]
        if args == ["get-state"]:
            value = self.state
        elif args == ["get-serialno"]:
            value = self.serial
        elif args == ["shell", "id", "-u"]:
            value = self.uid
        elif args == ["shell", "am", "get-current-user"]:
            value = self.profile
        elif args == ["shell", "pm", "path", "--user", "0", "dev.kitsunemask.manager"]:
            value = self.paths.pop(0)
        elif args[:2] == ["pull", APK]:
            self.local = Path(args[2])
            with self.local.open("xb") as file:
                file.write(CONTENT)
            value = ""
        elif args == ["shell", "sha256sum", APK]:
            self.assertTrue(self.verified)
            value = self.digest + "  " + APK
        else:
            self.fail(f"Unexpected read: {args}")
        return (value + "\r\n").encode()

    def rejected(self):
        with self.assertRaises(ValueError):
            package_access.connect(SERIAL, 5244)
        self.start.assert_not_called()

    def test_exactly_one_device_is_required(self):
        for args in ([], ["-s", SERIAL, "-s", SERIAL], ["-s", SERIAL, "--serial", "SECOND"]):
            with self.subTest(args=args), redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exc:
                package_access.main(args)
            self.assertEqual(exc.exception.code, 2)
        self.select.assert_not_called()
        self.start.assert_not_called()

    def test_invalid_selection_rejected_before_connection(self):
        for serial, port in (("", 5244), ("-x", 5244), ("a b", 5244), ("a\n", 5244),
                             ("a" * 256, 5244), (SERIAL, 0), (SERIAL, 65536)):
            with self.subTest(serial=serial, port=port), self.assertRaises(ValueError):
                package_access.connect(serial, port)
        self.select.assert_not_called()
        self.read.assert_not_called()
        self.start.assert_not_called()

    def test_device_state_identity_and_owner_required(self):
        for attr, value in (("state", "offline"), ("state", "unauthorized"), ("serial", "SECOND"),
                            ("uid", "0"), ("uid", "10100"), ("profile", "10")):
            with self.subTest(attr=attr, value=value), patch.object(self, attr, value):
                self.rejected()
        self.assertIsNone(self.local)

    def test_single_installed_manager_required(self):
        legacy = "/data/app/dev.kitsunemask.manager-1/base.apk"
        for path in (APK, legacy):
            self.assertEqual(package_access.installed_path("package:" + path), path)
        for result in ("", APK, "package:" + APK + "\npackage:" + legacy,
                       "package:" + APK.replace("manager-", "manager.other-"),
                       "package:" + APK.replace("/data/app/", "/sdcard/"),
                       "package:" + APK.replace("base.apk", "split.apk"),
                       "package:" + APK.replace("base.apk", "../base.apk"),
                       "package:" + APK + " ", "package:" + APK + "\n"):
            with self.subTest(result=result), self.assertRaises(ValueError):
                package_access.installed_path(result)

    def test_ambiguous_path_stops_before_file_transfer(self):
        self.paths[0] += "\npackage:" + APK
        self.rejected()
        self.assertIsNone(self.local)

    def test_different_signer_is_rejected_even_with_matching_package_and_digest(self):
        self.certificate = b"unrelated signer"
        self.rejected()
        self.assertTrue(self.verified)
        self.assertFalse(self.local.exists())

    def test_changed_digest_is_rejected(self):
        self.digest = sha256(CONTENT + b"changed").hexdigest()
        self.rejected()
        self.assertTrue(self.verified)

    def test_changed_installation_path_is_rejected(self):
        self.paths[1] = "package:" + APK.replace("A_b9", "New")
        self.rejected()
        self.assertTrue(self.verified)

    def test_verified_manager_stays_on_selected_transport(self):
        package_access.connect(SERIAL, 5244)
        self.select.assert_called_once_with(SERIAL, 5244)
        self.assertTrue(self.verified)
        self.assertFalse(self.local.exists())
        self.assertEqual(self.paths, [])
        self.start.assert_called_once()
        self.assertEqual(self.start.call_args.args[0][:7], TARGET)
        self.assertTrue(self.start.call_args.kwargs["check"])
        self.assertGreater(self.start.call_args.kwargs["timeout"], 0)
