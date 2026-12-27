"""Read-only checks for a named, already running Android SDK emulator."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def properties(text):
    return dict(line.split("=", 1) for line in text.splitlines()
                if "=" in line and not line.startswith("#"))


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


class Emulator:
    def __init__(self, serial, server_port):
        require(re.fullmatch(r"emulator-[0-9]{4,5}", serial) and 0 < int(serial[9:]) < 65535,
                "Specify an emulator-NNNN serial")
        require(0 < server_port <= 65535, "Invalid ADB server port")
        self.command = ["adb", "-P", str(server_port), "-s", serial]

    def read(self, *args):
        # Older AOSP emulators sometimes drop a single shell transport after
        # a reboot. Only retry that read, always on the same explicit serial.
        cmd = self.command + list(args)
        for attempt in range(3):
            try:
                return subprocess.check_output(cmd, timeout=45)
            except subprocess.CalledProcessError as error:
                if error.returncode != 255 or attempt == 2:
                    raise
                time.sleep(1)

    def shell(self, command):
        return self.read("shell", command).decode("utf-8").strip()


def check(device, state, apk=None):
    require(state in ("active", "manager", "stock"), "Unknown state")
    require((apk is None) == (state == "stock"), "Provide --apk for active or manager only")
    props = properties((ROOT / "app/gradle.properties").read_text(encoding="utf-8"))
    package = props["magisk.applicationId"]
    require(re.fullmatch(r"[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+", package), "Invalid package")
    require(device.shell("getprop ro.kernel.qemu") == "1" or device.shell("getprop ro.boot.qemu") == "1",
            "Android SDK emulator required")
    require(device.shell("getprop sys.boot_completed") == "1", "Boot incomplete")
    require(device.shell("getenforce") == "Enforcing", "Expected SELinux Enforcing")
    result = {
        "api": int(device.shell("getprop ro.build.version.sdk")),
        "abi": device.shell("getprop ro.product.cpu.abi"),
        "state": state,
        "selinux": "Enforcing",
    }
    # On a missing package some Android releases exit nonzero. A successful
    # package list is required to distinguish absence from a failed command.
    listed = device.shell("pm list packages " + package).splitlines()
    require(all(line.startswith("package:") for line in listed), "Unexpected package list")
    installed = "package:" + package in listed
    require(installed == (state != "stock"), "Unexpected manager installation state")
    if installed:
        path = device.shell("pm path " + package)
        require(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~=+-]+/base\.apk", path)
                and ".." not in path, "Expected one base APK")
        digest = hashlib.sha256(device.read("exec-out", "cat", path[8:])).hexdigest()
        require(digest == hashlib.sha256(apk.read_bytes()).hexdigest(), "Installed APK differs")
        result["apk_sha256"] = digest
    prefix = "PATH=$PATH:/debug_ramdisk:/sbin; "
    binary = device.shell(prefix + "command -v magisk || true")
    running = device.shell("pidof magiskd || true")
    if state == "active":
        require(binary.startswith("/") and re.fullmatch(r"[1-9][0-9]*(?: [1-9][0-9]*)*", running),
                "Core missing or inactive")
        with zipfile.ZipFile(apk) as archive:
            meta = properties(archive.comment.decode("utf-8"))
        version = device.shell(prefix + "magisk -v")
        code = device.shell(prefix + "magisk -V")
        require(version.split(":")[0] == meta["version"] and code == meta["versionCode"],
                "Core does not match APK metadata")
        result.update(core=version, code=int(code))
    else:
        require(not binary and not running, "Unexpected Magisk executable or process")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("state", choices=("stock", "manager", "active"))
    parser.add_argument("--serial", required=True, help="SDK emulator serial, such as emulator-5554")
    parser.add_argument("--server-port", type=int, default=5037)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args()
    try:
        result = check(Emulator(args.serial, args.server_port), args.state, args.apk)
    except (OSError, KeyError, ValueError, subprocess.SubprocessError, zipfile.BadZipFile) as exc:
        print(f"AVD check failed — {exc}", file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
