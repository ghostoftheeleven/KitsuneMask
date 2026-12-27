"""Start the Kitsune ADB service (UID 2000) on an already authorized shell device."""
import argparse
import re
import subprocess
import sys

if __package__:
    from .phone_check import transport_id
else:
    from phone_check import transport_id


PACKAGE = "dev.kitsunemask.manager"
ENTRY = "dev.kitsunemask.bridge.service.ServiceMain"
APK_PATH = re.compile(
    r"/data/app/(?:~~[A-Za-z0-9=_+-]+/)?dev[.]kitsunemask[.]manager-[A-Za-z0-9=_+-]+/base[.]apk"
)
SERIAL_RE = re.compile(r"[A-Za-z0-9_\[][A-Za-z0-9_.:%\[\]-]{0,254}")


def installed_path(result):
    if not isinstance(result, str) or not result.startswith("package:"):
        raise ValueError("Expected package: path")
    path = result.removeprefix("package:")
    if not APK_PATH.fullmatch(path):
        raise ValueError("Expected the installed single Kitsune APK path")
    return path


def start_shell_command(source_dir):
    """Fixed detached launch command. Path alphabet excludes quotes and spaces."""
    if not isinstance(source_dir, str) or not APK_PATH.fullmatch(source_dir):
        raise ValueError("Invalid manager APK path")
    command = (
        f"CLASSPATH='{source_dir}' /system/bin/app_process /system/bin "
        f"--nice-name=kitsune_service {ENTRY} --mode=adb"
    )
    return f"({command} </dev/null >/dev/null 2>&1 &)"


def connect(serial, port):
    if not isinstance(serial, str) or not SERIAL_RE.fullmatch(serial):
        raise ValueError("Invalid ADB serial")
    if not isinstance(port, int) or isinstance(port, bool) or not 1 <= port <= 65535:
        raise ValueError("Invalid ADB server port")
    target = transport_id(serial, port)
    command = ["adb", "-H", "127.0.0.1", "-P", str(port), "-t", str(target)]

    def read(*args):
        return subprocess.check_output(
            command + list(args), timeout=12,
            stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        ).decode("utf-8").rstrip("\r\n")

    if (read("get-state") != "device" or read("get-serialno") != serial or
            read("shell", "id", "-u") != "2000" or read("shell", "am", "get-current-user") != "0"):
        raise ValueError("Expected the owner profile and Android shell")
    path = installed_path(read("shell", "pm", "path", "--user", "0", PACKAGE))
    launch = start_shell_command(path) + " && echo KITSUNE_ADB_STARTED"
    output = subprocess.check_output(
        command + ["shell", "-T", launch], timeout=15,
        stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    ).decode("utf-8")
    if "KITSUNE_ADB_STARTED" not in output.splitlines():
        raise ValueError("ADB launch command did not confirm execution")
    if installed_path(read("shell", "pm", "path", "--user", "0", PACKAGE)) != path:
        raise ValueError("Manager package changed while launching")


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
        print("Connection failed. Check device authorization, Android shell, "
              "the owner profile and the installed Kitsune manager.", file=sys.stderr)
        return 1
    print("Kitsune ADB service start requested. Confirm running status in the Kitsune card.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
