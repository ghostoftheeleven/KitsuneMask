"""Verify phone diagnostics with synthetic ADB responses only."""
import base64
from contextlib import redirect_stderr, redirect_stdout
from io import BytesIO, StringIO
import json
import subprocess
import sys
import unittest
from unittest.mock import patch

if __package__:
    from . import phone_check
else:
    import phone_check


USB = "ANDROID123_TEST"
WIFI = "192.0.2.17:38791"
FS = ["shell", "stat", "-f", "-c", "%T", "/system"]
PROPS = {
    "ro.build.version.sdk": "36",
    "ro.product.cpu.abi": "arm64-v8a",
    "ro.build.type": "user",
    "ro.boot.flash.locked": "1",
    "ro.boot.verifiedbootstate": "green",
    "ro.build.ab_update": "true",
    "ro.virtual_ab.enabled": "false",
    "ro.boot.dynamic_partitions": "1",
    "ro.boot.slot_suffix": "_a",
}


def selection(number):
    return BytesIO(b"OKAY" + number.to_bytes(8, sys.byteorder))


class PhoneTests(unittest.TestCase):
    def setUp(self):
        self.replies = PROPS.copy()
        self.state = "device"
        self.serial = USB
        self.fs = "erofs"
        self.shell_uid = "2000"
        self.ack = "Result: Bundle[{accepted=true}]"
        server = patch("socket.create_connection")
        self.connect = server.start()
        self.addCleanup(server.stop)
        self.conn = self.connect.return_value.__enter__.return_value
        self.conn.makefile.side_effect = lambda _: selection(29)
        client = patch("subprocess.check_output", side_effect=self.reply)
        self.adb = client.start()
        self.addCleanup(client.stop)

    def reply(self, command, **kwargs):
        self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
        self.assertEqual(kwargs["stdin"], subprocess.DEVNULL)
        self.assertGreater(kwargs["timeout"], 0)
        args = command[7:]
        if args == ["get-state"]:
            value = self.state
        elif args == ["get-serialno"]:
            value = self.serial
        elif args == FS:
            if self.fs is None:
                raise subprocess.CalledProcessError(1, args)
            value = self.fs
        elif args == ["shell", "id", "-u"]:
            value = self.shell_uid
        elif args[:3] == ["shell", "content", "call"]:
            value = self.ack
        else:
            self.assertEqual(args[:2], ["shell", "getprop"])
            self.assertEqual(len(args), 3)
            value = self.replies[args[2]]
        return (value + "\r\n").encode()

    def test_explicit_target_and_allowlist(self):
        for serial in (USB, WIFI, "adb-phone-A1B2._adb-tls-connect._tcp", "[2001:db8::1]:37413"):
            self.serial = serial
            self.adb.reset_mock()
            self.conn.reset_mock()
            result = phone_check.check(serial, 5244)
            self.assertEqual(result, {
                "api": 36, "abi": "arm64-v8a", "build_type": "user",
                "flash_locked": True, "verified_boot": "green", "ab_updates": True,
                "virtual_ab": False, "dynamic_partitions": True, "slot_suffix": "_a",
                "scope": "read-only", "firmware_compatibility": "not_assessed", "system_fs": "erofs",
            })
            self.connect.assert_called_with(("127.0.0.1", 5244), timeout=5)
            message = "host:tport:serial:" + serial
            expected = (f"{len(message):04x}" + message).encode()
            self.assertEqual([call.args[0] for call in self.conn.sendall.call_args_list],
                             [expected, expected])
            commands = [call.args[0] for call in self.adb.call_args_list]
            for command in commands:
                self.assertEqual(command[:7], ["adb", "-H", "127.0.0.1", "-P", "5244", "-t", "29"])
            checks = [["get-state"], ["get-serialno"]]
            reads = [["shell", "getprop", prop] for prop in PROPS]
            self.assertEqual([command[7:] for command in commands], checks + reads + [FS] + checks)

    def test_filesystem_is_optional_and_filtered(self):
        for fs in (None, "", "UNKNOWN", "ext4\n" + WIFI, USB):
            self.fs = fs
            self.assertIsNone(phone_check.check(USB)["system_fs"])
        for fs in ("ext2/ext3", "ext4", "overlayfs", "EROFS"):
            self.fs = fs
            self.assertEqual(phone_check.check(USB)["system_fs"], fs.lower())

    def test_explicit_report_contains_only_checked_fields_on_same_transport(self):
        self.serial = WIFI
        self.replies["ro.build.type"] = USB
        self.fs = WIFI
        local = phone_check.check(WIFI)
        for app in ("phone", "manager"):
            self.adb.reset_mock()
            out = StringIO()
            with redirect_stdout(out):
                status = phone_check.main(["-s", WIFI, "--server-port", "5244", "--send-to", app])
            self.assertEqual(status, 0)
            self.assertEqual(json.loads(out.getvalue()), local)
            commands = [call.args[0] for call in self.adb.call_args_list]
            for command in commands:
                self.assertEqual(command[:7], ["adb", "-H", "127.0.0.1", "-P", "5244", "-t", "29"])
            self.assertEqual(commands[-2][7:], ["shell", "id", "-u"])
            self.assertEqual(sum("content" in command for command in commands), 1)
            self.assertEqual(commands[-1][7:-1], [
                "shell", "content", "call", "--uri", f"content://dev.kitsunemask.{app}.kitsune.check",
                "--method", "report", "--arg",
            ])
            encoded = commands[-1][-1]
            self.assertRegex(encoded, r"^[A-Za-z0-9_-]+$")
            decoded = base64.urlsafe_b64decode(encoded + "=" * (-len(encoded) % 4)).decode("ascii")
            self.assertEqual(json.loads(decoded), local)
            self.assertNotIn(USB, decoded)
            self.assertNotIn(WIFI, decoded)

    def test_only_shell_may_submit_on_verified_transport(self):
        for uid in ("0", "1000", "10002", "", "2000\n0"):
            self.shell_uid = uid
            with self.assertRaises(ValueError):
                phone_check.check(USB, send_to="phone")
        self.shell_uid = "2000"
        self.conn.makefile.side_effect = [selection(29), selection(31)]
        with self.assertRaises(ValueError):
            phone_check.check(USB, send_to="manager")
        self.assertFalse(any("content" in call.args[0] for call in self.adb.call_args_list))

    def test_transfer_requires_explicit_acknowledgment_without_retry(self):
        for reply in ("", "Result: null", "Result: Bundle[{accepted=false}]",
                      "Result: Bundle[{unaccepted=true}]", "accepted=true",
                      "Result: Bundle[{accepted=true}]\n" + WIFI, USB):
            self.ack = reply
            self.adb.reset_mock()
            out, err = StringIO(), StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                status = phone_check.main(["-s", USB, "--send-to", "phone"])
            self.assertEqual(status, 1)
            self.assertEqual(out.getvalue(), "")
            self.assertNotIn(USB, err.getvalue())
            self.assertNotIn(WIFI, err.getvalue())
            self.assertEqual(sum("content" in c.args[0] for c in self.adb.call_args_list), 1)

    def test_arbitrary_and_ambiguous_destinations_are_rejected(self):
        with self.assertRaises(ValueError):
            phone_check.check(USB, send_to="content://example.org")
        for argv in (["--send-to", WIFI], ["--send-to", "phone", "--send-to", "manager"]):
            err = StringIO()
            with redirect_stderr(err), self.assertRaises(SystemExit) as exc:
                phone_check.main(["-s", USB] + argv)
            self.assertEqual(exc.exception.code, 2)
            self.assertNotIn(USB, err.getvalue())
            self.assertNotIn(WIFI, err.getvalue())
        self.connect.assert_not_called()
        self.adb.assert_not_called()

    def test_no_implicit_or_ambiguous_selection(self):
        for serial, port in (("", 5037), ("-d", 5037), ("a\nb", 5037), ("a;b", 5037),
                             ("ü", 5037), (USB, 0), (USB, 65536)):
            with self.assertRaises(ValueError):
                phone_check.check(serial, port)
        for argv in ([], ["-s", USB, "-s", WIFI], ["-s", USB, WIFI],
                     ["-s", USB, "--server-port", WIFI]):
            err = StringIO()
            with redirect_stderr(err), self.assertRaises(SystemExit) as exc:
                phone_check.main(argv)
            self.assertEqual(exc.exception.code, 2)
            self.assertNotIn(USB, err.getvalue())
            self.assertNotIn(WIFI, err.getvalue())
        self.connect.assert_not_called()
        self.adb.assert_not_called()

    def test_unavailable_transport_never_runs_cli(self):
        for response in (b"FAIL", b"OKAY", b"OKAY\x01", b"OKAY" + bytes(8)):
            self.conn.makefile.side_effect = [BytesIO(response)]
            with self.assertRaises(ValueError):
                phone_check.check(USB)
        self.connect.side_effect = ConnectionRefusedError()
        with self.assertRaises(ConnectionRefusedError):
            phone_check.check(USB)
        self.adb.assert_not_called()

    def test_wrong_state_or_serial_before_reading(self):
        for state, serial in (("unauthorized", USB), ("offline", USB), ("recovery", USB),
                              ("device", WIFI)):
            self.state, self.serial = state, serial
            with self.assertRaises(ValueError):
                phone_check.check(USB)
        self.assertFalse(any("shell" in call.args[0] for call in self.adb.call_args_list))

    def test_change_during_read_discards_report(self):
        self.conn.makefile.side_effect = [selection(29), selection(30)]
        with self.assertRaises(ValueError):
            phone_check.check(USB)
        self.conn.makefile.side_effect = [selection(29)]
        self.adb.side_effect = [b"device", USB.encode()] + [b""] * (len(PROPS) + 1) + [b"offline"]
        with self.assertRaises(ValueError):
            phone_check.check(USB)

    def test_unrecognized_values_are_redacted(self):
        self.serial = WIFI
        self.replies = {key: USB + "\n" + WIFI for key in PROPS}
        self.replies["ro.boot.flash.locked"] = ""
        output = StringIO()
        with redirect_stdout(output):
            self.assertEqual(phone_check.main(["-s", WIFI]), 0)
        result = json.loads(output.getvalue())
        self.assertEqual(sum(value is None for value in result.values()), len(PROPS))
        self.assertNotIn(WIFI, output.getvalue())
        self.assertNotIn(USB, output.getvalue())

    def test_client_errors_are_redacted(self):
        for error in (OSError(WIFI), subprocess.TimeoutExpired([USB], 10),
                      subprocess.CalledProcessError(1, [USB], stderr=WIFI)):
            self.adb.side_effect = error
            output, err = StringIO(), StringIO()
            with redirect_stdout(output), redirect_stderr(err):
                self.assertEqual(phone_check.main(["-s", USB]), 1)
            self.assertEqual(output.getvalue(), "")
            self.assertNotIn(USB, err.getvalue())
            self.assertNotIn(WIFI, err.getvalue())


if __name__ == "__main__":
    unittest.main()
