"""Verify PC ADB start helper safeguards with synthetic responses and no device."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import subprocess
import unittest
from unittest.mock import patch

if __package__:
    from . import service_command
else:
    import service_command


SERIAL = "ANDROID_TEST"
TARGET = ["adb", "-H", "127.0.0.1", "-P", "5244", "-t", "29"]
APK = "/data/app/~~Abc-1==/dev.kitsunemask.manager-A_b9==/base.apk"


class ServiceCommandTest(unittest.TestCase):
    def reset_state(self):
        self.state = "device"
        self.serial = SERIAL
        self.uid = "2000"
        self.profile = "0"
        self.paths = ["package:" + APK, "package:" + APK]
        self.launch_output = "KITSUNE_ADB_STARTED\n"
        self.launch_command = None

    def setUp(self):
        self.reset_state()

        def mock(patcher):
            self.addCleanup(patcher.stop)
            return patcher.start()

        mock(patch("subprocess.Popen", side_effect=AssertionError("Unexpected subprocess")))
        mock(patch("subprocess.run", side_effect=AssertionError("Unexpected run")))
        mock(patch("socket.create_connection", side_effect=AssertionError("Unexpected socket")))
        self.select = mock(patch.object(service_command, "transport_id", return_value=29))
        self.read = mock(patch("subprocess.check_output", side_effect=self.reply))

    def reply(self, command, **kwargs):
        self.assertEqual(command[:7], TARGET)
        self.assertEqual(kwargs["stdin"], subprocess.DEVNULL)
        self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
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
        elif args[:2] == ["shell", "-T"]:
            self.launch_command = args[2]
            value = self.launch_output
        else:
            raise AssertionError(f"Unexpected adb args: {args}")
        return value.encode("utf-8")

    def test_valid_installed_paths(self):
        for path in (
            APK,
            "/data/app/dev.kitsunemask.manager-1/base.apk",
            "/data/app/~~_+=-Abc==/dev.kitsunemask.manager-123_xY/base.apk",
        ):
            self.assertEqual(service_command.installed_path("package:" + path), path)

    def test_rejects_wrong_or_unsafe_paths(self):
        for bad in (
            "/data/app/dev.kitsunemask.manager-1/base.apk ",
            "/data/app/dev.kitsunemask.manager-1/base.apk\n",
            "/data/app/dev.other-1/base.apk",
            "/data/local/tmp/base.apk",
            "/data/app/../dev.kitsunemask.manager-1/base.apk",
            "/data/app/a b/dev.kitsunemask.manager-1/base.apk",
            "/data/app/a'/dev.kitsunemask.manager-1/base.apk",
            "/data/app/dev.kitsunemask.manager-1/base.apk/extra",
        ):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                service_command.installed_path("package:" + bad)
            with self.subTest(command=bad), self.assertRaises(ValueError):
                service_command.start_shell_command(bad)
        for raw in (APK, "", None, "package:APK\n"):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                service_command.installed_path(raw)

    def test_start_command_is_fixed_and_detached(self):
        expected = (
            f"(CLASSPATH='{APK}' /system/bin/app_process /system/bin "
            f"--nice-name=kitsune_service dev.kitsunemask.bridge.service.ServiceMain --mode=adb "
            "</dev/null >/dev/null 2>&1 &)"
        )
        self.assertEqual(service_command.start_shell_command(APK), expected)

    def test_connect_starts_only_mode_adb_and_verifies_shell(self):
        service_command.connect(SERIAL, 5244)
        self.select.assert_called_once_with(SERIAL, 5244)
        self.assertEqual(self.paths, [])
        self.assertIsNotNone(self.launch_command)
        self.assertIn("--mode=adb", self.launch_command)
        self.assertNotIn("--mode=root", self.launch_command)
        self.assertIn(APK, self.launch_command)
        self.assertTrue(self.launch_command.endswith("&& echo KITSUNE_ADB_STARTED"))
        self.assertEqual(self.read.call_count, 7)

    def test_rejects_wrong_device_identity_or_profile(self):
        for field, value in (
            ("state", "unauthorized"), ("serial", "OTHER"), ("uid", "0"), ("profile", "10"),
        ):
            self.reset_state()
            self.read.reset_mock()
            setattr(self, field, value)
            with self.subTest(field=field), self.assertRaises(ValueError):
                service_command.connect(SERIAL, 5244)
            self.assertIsNone(self.launch_command)

    def test_rejects_invalid_selection_inputs_before_socket(self):
        self.select.side_effect = AssertionError("transport_id should not be called")
        for serial, port in (
            ("", 5244), ("bad serial", 5244), ("a;id", 5244), (SERIAL + "\n", 5244),
            (SERIAL, 0), (SERIAL, 65536), (SERIAL, -1), (SERIAL, True),
        ):
            with self.subTest(serial=serial, port=port), self.assertRaises(ValueError):
                service_command.connect(serial, port)
        self.read.assert_not_called()

    def test_launch_must_echo_marker_and_keep_same_path(self):
        self.launch_output = "error\n"
        with self.assertRaises(ValueError):
            service_command.connect(SERIAL, 5244)

        self.reset_state()
        self.paths = ["package:" + APK, "package:/data/app/dev.kitsunemask.manager-9/base.apk"]
        with self.assertRaises(ValueError):
            service_command.connect(SERIAL, 5244)

    def test_main_requires_one_serial_and_handles_errors(self):
        with self.assertRaises(SystemExit), redirect_stderr(StringIO()):
            service_command.main([])
        with self.assertRaises(SystemExit), redirect_stderr(StringIO()):
            service_command.main(["-s", "A", "-s", "B"])

        out, err = StringIO(), StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            self.assertEqual(service_command.main(["-s", SERIAL, "--server-port", "5244"]), 0)
        self.assertIn("Kitsune ADB service", out.getvalue())

        self.select.side_effect = ValueError("no transport")
        with redirect_stderr(err):
            self.assertEqual(service_command.main(["-s", SERIAL, "--server-port", "5244"]), 1)


if __name__ == "__main__":
    unittest.main()
