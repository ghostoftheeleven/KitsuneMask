"""Read a few Android properties from one already authorized USB or wireless ADB device."""
import argparse
import base64
import json
import re
import socket
import subprocess
import sys


REPORT_URIS = {
    "phone": "content://dev.kitsunemask.phone.kitsune.check",
    "manager": "content://dev.kitsunemask.manager.kitsune.check",
}
FLAGS = {"1": True, "true": True, "0": False, "false": False}
FILESYSTEMS = {
    "erofs", "ext2", "ext3", "ext4", "ext2/ext3", "ext2/ext3/ext4", "f2fs",
    "overlay", "overlayfs", "ramfs", "rootfs", "squashfs", "tmpfs",
}
PROPERTIES = {
    "api": ("ro.build.version.sdk", {str(i): i for i in range(1, 100)}),
    "abi": ("ro.product.cpu.abi", ("arm64-v8a", "armeabi-v7a", "x86", "x86_64", "riscv64")),
    "build_type": ("ro.build.type", ("user", "userdebug", "eng")),
    "flash_locked": ("ro.boot.flash.locked", FLAGS),
    "verified_boot": ("ro.boot.verifiedbootstate", ("green", "yellow", "orange", "red")),
    "ab_updates": ("ro.build.ab_update", FLAGS),
    "virtual_ab": ("ro.virtual_ab.enabled", FLAGS),
    "dynamic_partitions": ("ro.boot.dynamic_partitions", FLAGS),
    "slot_suffix": ("ro.boot.slot_suffix", ("_a", "_b")),
}


def transport_id(serial, port):
    # ADB's -t needs an ID. The CLI's devices -l would enumerate unrelated
    # devices. Use only the selection request from AOSP adb_client.cpp instead.
    # It also fails before invoking the CLI if no local server is running.
    request = ("host:tport:serial:" + serial).encode("ascii")
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(f"{len(request):04x}".encode("ascii") + request)
        with conn.makefile("rb") as stream:
            if stream.read(4) != b"OKAY":
                raise ValueError("Unavailable ADB transport")
            data = stream.read(8)
    if len(data) != 8 or not any(data):
        raise ValueError("Invalid ADB transport")
    return int.from_bytes(data, sys.byteorder)


def check(serial, port=5037, send_to=None):
    if send_to is not None and send_to not in REPORT_URIS:
        raise ValueError("Invalid report destination")
    if not 1 <= port <= 65535 or not re.fullmatch(
            r"[A-Za-z0-9_\[][A-Za-z0-9_.:%\[\]-]{0,254}", serial):
        raise ValueError("Invalid ADB selection")
    target = transport_id(serial, port)
    command = ["adb", "-H", "127.0.0.1", "-P", str(port), "-t", str(target)]

    def adb(*args):
        output = subprocess.check_output(
            command + list(args), timeout=10,
            stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        return output.decode("utf-8").rstrip("\r\n")

    def validate():
        if adb("get-state") != "device" or adb("get-serialno") != serial:
            raise ValueError("Device unavailable or selection mismatch")

    validate()
    result = {"scope": "read-only", "firmware_compatibility": "not_assessed"}
    for key, (prop, choices) in PROPERTIES.items():
        value = adb("shell", "getprop", prop)
        # Never pass free-form device strings, unique IDs or addresses through.
        if isinstance(choices, dict):
            result[key] = choices.get(value)
        else:
            result[key] = value if value in choices else None
    # This is the filesystem visible at /system in the shell's namespace.
    # A filesystem name alone says nothing about write access.
    try:
        fs = adb("shell", "stat", "-f", "-c", "%T", "/system").lower()
    except subprocess.CalledProcessError:
        fs = None  # Older Android releases may lack this stat format.
    result["system_fs"] = fs if fs in FILESYSTEMS else None
    validate()
    if transport_id(serial, port) != target:
        raise ValueError("ADB transport changed")
    if send_to is not None:
        if adb("shell", "id", "-u") != "2000":
            raise ValueError("Expected the Android shell UID")
        # Send only the report produced above. Never accept a file, URI or
        # user-provided argument as the payload of the provider call.
        data = json.dumps(result, sort_keys=True, separators=(",", ":")).encode("ascii")
        payload = base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")
        reply = adb("shell", "content", "call", "--uri", REPORT_URIS[send_to],
                    "--method", "report", "--arg", payload)
        if reply != "Result: Bundle[{accepted=true}]":
            raise ValueError("Report not acknowledged")
    return result


class Parser(argparse.ArgumentParser):
    def error(self, message):
        # Standard argparse errors may echo a serial or a network endpoint.
        self.print_usage(sys.stderr)
        self.exit(2, "Specify one device and at most one report destination. See --help.\n")


def main(argv=None):
    parser = Parser(description=__doc__, allow_abbrev=False,
                    epilog="JSON null means unavailable or unknown. A successful read does "
                           "not establish firmware compatibility or write access.")
    parser.add_argument("-s", "--serial", required=True, action="append", metavar="SERIAL",
                        help="Exact identifier of the already connected device")
    parser.add_argument("--server-port", type=int, default=5037, metavar="PORT",
                        help="Port of the running local ADB server (default 5037)")
    parser.add_argument("--send-to", action="append", choices=tuple(REPORT_URIS),
                        help="Also send the report to the selected app on the same device. "
                             "Open the app and authorize receipt first. Default is local output only.")
    args = parser.parse_args(argv)
    if len(args.serial) != 1 or len(args.send_to or []) > 1:
        parser.error("Multiple selections")
    try:
        result = check(args.serial[0], args.server_port, args.send_to[0] if args.send_to else None)
    except (OSError, ValueError, subprocess.SubprocessError):
        if args.send_to:
            print("Transfer unconfirmed. Verify the selected device, Android shell UID "
                  "and permission to receive in the open app.", file=sys.stderr)
        else:
            print("Check failed. Verify the local ADB server, device authorization and selection.",
                  file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
