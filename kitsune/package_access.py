"""Run one pre-approved, five-minute Kitsune package session on an authorized device."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

if __package__:
    from .phone_check import transport_id
    from .verify_apk import signer
else:
    from phone_check import transport_id
    from verify_apk import signer


PACKAGE = "dev.kitsunemask.manager"
ENTRY = "dev.kitsunemask.bridge.packages.PackageLink"


def installed_path(result):
    path = result.removeprefix("package:")
    if not result.startswith("package:") or not re.fullmatch(
        r"/data/app/(?:~~[A-Za-z0-9=_+-]+/)?dev[.]kitsunemask[.]manager-[A-Za-z0-9=_+-]+/base[.]apk", path
    ):
        raise ValueError("Expected the installed single Kitsune APK")
    return path


def connect(serial, port):
    if not 1 <= port <= 65535 or not re.fullmatch(
            r"[A-Za-z0-9_\[][A-Za-z0-9_.:%\[\]-]{0,254}", serial):
        raise ValueError("Invalid ADB selection")
    target = transport_id(serial, port)
    command = ["adb", "-H", "127.0.0.1", "-P", str(port), "-t", str(target)]

    def read(*args):
        return subprocess.check_output(command + list(args), timeout=12, stdin=subprocess.DEVNULL,
                                       stderr=subprocess.DEVNULL).decode("utf-8").rstrip("\r\n")

    if (read("get-state") != "device" or read("get-serialno") != serial or
            read("shell", "id", "-u") != "2000" or read("shell", "am", "get-current-user") != "0"):
        raise ValueError("Expected the owner profile and Android shell")
    path = installed_path(read("shell", "pm", "path", "--user", "0", PACKAGE))
    # Never run code merely because its package name is right. Resolve and verify
    # the installed file on the same transport, including its signing certificate.
    with tempfile.TemporaryDirectory(prefix="kitsune-check-") as directory:
        local = Path(directory) / "manager.apk"
        read("pull", path, str(local))
        cert = json.loads(Path(__file__).with_name("release.json").read_text())["certificate_sha256"]
        signer(local, cert)
        digest = sha256(local.read_bytes()).hexdigest()
    if read("shell", "sha256sum", path).split()[:1] != [digest] or (
            installed_path(read("shell", "pm", "path", "--user", "0", PACKAGE)) != path):
        raise ValueError("Manager changed during approval")
    # Foreground process, no upload, no boot hooks and no configurable commands.
    subprocess.run(command + ["shell", "-T", "CLASSPATH=" + path,
                              "/system/bin/app_process", "/system/bin", ENTRY],
                   check=True, timeout=315, stdin=subprocess.DEVNULL)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("-s", "--serial", action="append", required=True, metavar="SERIAL")
    parser.add_argument("--server-port", type=int, default=5037)
    args = parser.parse_args(argv)
    if len(args.serial) != 1:
        parser.error("Select exactly one connected device")
    try:
        connect(args.serial[0], args.server_port)
    except (OSError, ValueError, subprocess.SubprocessError):
        print("Connection failed. Check device authorization, the signed manager, "
              "the pending decision in Kitsune and the Android SDK tools.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
