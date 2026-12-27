"""Check the local Kitsune debug build before emulator testing. Does not install it."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
import zipfile


ROOT = Path(__file__).resolve().parents[1]
# ELF class and e_machine. The ABI directory alone does not identify the binary.
ELF_ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
ABIS = set(ELF_ABIS)
LIBS = {"magisk", "magiskboot", "magiskinit", "magiskpolicy", "init-ld", "bootctl", "busybox"}


def properties(text):
    return dict(line.split("=", 1) for line in text.splitlines()
                if "=" in line and not line.startswith("#"))


def check_payload(path, app_id, version, code, abis):
    with zipfile.ZipFile(path) as apk:
        names = set(apk.namelist())
        if len(names) != len(apk.infolist()) or apk.testzip():
            raise ValueError("Повреждённый архив или повторяющиеся имена файлов")
        meta = properties(apk.comment.decode("utf-8"))
        if meta.get("version") != version or meta.get("versionCode") != code:
            raise ValueError("Версия в метаданных APK расходится с параметрами сборки")
        actual = {name.split("/")[1] for name in names if name.startswith("lib/") and name.endswith(".so")}
        if not abis or actual != abis:
            raise ValueError(f"Не совпадает список ABI. В APK присутствуют {sorted(actual)}")
        for abi in sorted(abis):
            for lib in sorted(LIBS):
                name = f"lib/{abi}/lib{lib}.so"
                if name not in names:
                    raise ValueError(f"Отсутствует {name}")
                with apk.open(name) as stream:
                    header = stream.read(20)
                if (len(header) != 20 or header[:4] != b"\x7fELF" or header[5] != 1
                        or (header[4], int.from_bytes(header[18:20], "little")) != ELF_ABIS[abi]):
                    raise ValueError(f"Некорректный ELF или архитектура {name}")
            core = apk.read(f"lib/{abi}/libmagisk.so")
            if app_id.encode() not in core or version.encode() not in core:
                raise ValueError(f"Старая сборка системной части для {abi}")


def verify(path):
    gradle = properties((ROOT / "app/gradle.properties").read_text())
    flags = properties((ROOT / "app/build/flags.prop").read_text())
    version = flags["version"]
    code = gradle["magisk.versionCode"]
    app_id = gradle["magisk.applicationId"]
    if app_id in ("com.topjohnwu.magisk", "io.github.huskydg.magisk"):
        raise ValueError("Нужен собственный идентификатор приложения")
    subprocess.run(["apksigner", "verify", str(path)], check=True)
    badging = subprocess.check_output(["aapt2", "dump", "badging", str(path)], text=True)
    package = dict(re.findall(r"(\w+)='([^']*)'", badging.splitlines()[0]))
    if (package.get("name"), package.get("versionName"), package.get("versionCode")) != (app_id, version, code):
        raise ValueError("Идентификатор или версия приложения не совпадают с настройками сборки")
    if "application-label:'Kitsune Mask'" not in badging:
        raise ValueError("Неверная подпись ярлыка Kitsune Mask")
    check_payload(path, app_id, version, code, ABIS)
    print(f"Kitsune Mask {version} ({code}) · {app_id} · 4 ABI · подпись APK проверена")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, nargs="?", default=ROOT / "out/app-debug.apk")
    try:
        verify(parser.parse_args().apk)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        print(f"Проверка APK не пройдена — {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
