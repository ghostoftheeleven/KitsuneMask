"""Write a script-free text fixture for the SDK emulator module tests."""
import argparse
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile, ZipInfo


MANIFEST = """id=kitsune_qa_assets
name=Kitsune QA assets
version=1
versionCode=1
author=Kitsune Mask contributors
description=Temporary text markers for a disposable emulator
"""
MARKERS = {
    "root/system/fonts/kitsune-qa.txt": "kitsune\n",
    "root/system/fonts/kitsune-order.txt": "legacy\n",
    "system/fonts/kitsune-order.txt": "upstream\n",
    "root/system/fonts/kitsune-ignored.unsupported": "unsupported\n",
}


def write_fixture(path, skip_mount=False):
    entries = {"module.prop": MANIFEST, **MARKERS}
    if skip_mount:
        entries["skip_mount"] = ""
    with ZipFile(path, "x", ZIP_STORED) as target:
        for name, data in entries.items():
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            target.writestr(info, data.encode("ascii"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip", type=Path)
    parser.add_argument("--skip-mount", action="store_true")
    args = parser.parse_args()
    write_fixture(args.zip, args.skip_mount)
