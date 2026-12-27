"""Audit the phone preview without trusting packaging or signature metadata from it."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

from verify_apk import ABIS, ROOT, signer

PERMISSIONS = {"android.permission.INTERNET"}
PUBLIC_LIBS = {"libandroidx.graphics.path.so", "libconscrypt_jni.so", "libspake2.so"}


def audit_release_manifest(tree):
    # Check the merged APK. Debug clients must never bind to a signed preview.
    if "dev.kitsunemask.phone.permission.BINDER_TEST" in tree or re.search(
            r"^\s*E: service\b", tree, re.M):
        raise ValueError("Unexpected service or test permission in the phone preview")


def audit(badging, files):
    fields = dict(re.findall(r"(\w+)='([^']*)'", badging.partition("\n")[0]))
    if (fields.get("name"), fields.get("versionName"), fields.get("versionCode")) != (
            "dev.kitsunemask.phone", "31.1-kitsune.phone.2", "3110002"):
        raise ValueError("Unexpected phone preview package or version")
    permissions = set(re.findall(r"^uses-permission[^:]*: name='([^']*)'", badging, re.M))
    if permissions != PERMISSIONS:
        raise ValueError("Unexpected Android permissions")
    native = {name for name in files if name.endswith(".so")}
    if native != {f"lib/{abi}/{lib}" for abi in ABIS for lib in PUBLIC_LIBS}:
        raise ValueError("Unexpected native library or missing ABI")
    if any(name.startswith("META-INF/com/google/android/") or
           name.lower().endswith((".sh", ".apk", ".img", ".rc")) for name in files):
        raise ValueError("Unexpected installer payload")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--debug", action="store_true", help="Allow the separate local debug certificate")
    args = parser.parse_args()
    digest = json.loads((ROOT / "kitsune/release.json").read_text())["certificate_sha256"]
    cert = signer(args.apk, None if args.debug else digest)
    badging = subprocess.check_output(["aapt2", "dump", "badging", str(args.apk)], text=True)
    if not args.debug and "application-debuggable" in badging:
        raise ValueError("Unexpected debuggable app")
    if "application-debuggable" not in badging:
        audit_release_manifest(subprocess.check_output(
            ["aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", str(args.apk)], text=True
        ))
    with ZipFile(args.apk) as archive:
        if len(archive.namelist()) != len(set(archive.namelist())) or archive.testzip():
            raise ValueError("Corrupt or ambiguous archive")
        audit(badging, archive.namelist())
    print(badging.splitlines()[0])
    print("Certificate SHA-256", hashlib.sha256(cert).hexdigest())
    print("APK SHA-256", hashlib.sha256(args.apk.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
