"""Validate a local or published Kitsune APK without installing it."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import ssl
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


def check_payload(path, app_id, version, code, abis, certificate=None):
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
            if certificate is not None and certificate not in core:
                raise ValueError(f"Сертификат APK отсутствует в системной части для {abi}")


def signer(path, expected_cert=None):
    output = subprocess.check_output(
        ["apksigner", "verify", "--verbose", "--print-certs-pem", str(path)], text=True
    )
    if not re.search(r"^Verified using v2 scheme .*: true$", output, re.MULTILINE):
        raise ValueError("Отсутствует подпись APK Signature Scheme v2 для Android 7")
    certs = re.findall(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", output, re.S)
    if len(certs) != 1 or "Number of signers: 1" not in output.splitlines():
        raise ValueError("Ожидается единственный сертификат сборки")
    cert = ssl.PEM_cert_to_DER_cert(certs[0])
    digest = sha256(cert).hexdigest()
    if expected_cert is not None and digest != expected_cert.lower().replace(":", ""):
        raise ValueError("Отпечаток сертификата APK не соответствует ожидаемому")
    return cert


def published_identity(path, record):
    """Use a trusted copy of the release tag. Never take pins from the APK."""
    for field in ("sha256", "certificate_sha256"):
        if not re.fullmatch(r"[a-f0-9]{64}", str(record[field])):
            raise ValueError(f"Некорректное поле {field}")
    if path.stat().st_size != record["bytes"] or sha256(path.read_bytes()).hexdigest() != record["sha256"]:
        raise ValueError("Размер или SHA-256 APK не совпадает с опубликованным выпуском")
    return record["version"], record["certificate_sha256"]


def verify(path, expected_cert=None, published=False):
    gradle = properties((ROOT / "app/gradle.properties").read_text())
    if published:
        record = json.loads((ROOT / "kitsune/release.json").read_text(encoding="utf-8"))
        version, expected_cert = published_identity(path, record)
    else:
        flags = properties((ROOT / "app/build/flags.prop").read_text())
        version = flags["version"]
    code = gradle["magisk.versionCode"]
    manager_code = str(int(code) * 100 + int(gradle["magisk.kitsuneRevision"]))
    app_id = gradle["magisk.applicationId"]
    if app_id in ("com.topjohnwu.magisk", "io.github.huskydg.magisk"):
        raise ValueError("Нужен собственный идентификатор приложения")
    cert = signer(path, expected_cert)
    badging = subprocess.check_output(["aapt2", "dump", "badging", str(path)], text=True)
    package = dict(re.findall(r"(\w+)='([^']*)'", badging.partition("\n")[0]))
    if (package.get("name"), package.get("versionName"), package.get("versionCode")) != (app_id, version, manager_code):
        raise ValueError("Идентификатор или версия приложения не совпадают с настройками сборки")
    if "application-label:'Kitsune Mask'" not in badging:
        raise ValueError("Неверная подпись ярлыка Kitsune Mask")
    release = "application-debuggable" not in badging.splitlines()
    if published and not release:
        raise ValueError("Отладочную сборку нельзя использовать как опубликованный выпуск")
    check_payload(path, app_id, version, code, ABIS, cert if release or expected_cert else None)
    print(f"Kitsune Mask {version} ({manager_code}) · Magisk {code} · {app_id} · 4 ABI")
    print(f"SHA-256 APK {sha256(path.read_bytes()).hexdigest()}")
    print(f"SHA-256 сертификата APK {sha256(cert).hexdigest()}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, nargs="?", default=ROOT / "out/app-debug.apk")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--expected-cert", help="SHA-256 of the release signing certificate")
    mode.add_argument("--published", action="store_true", help="Use this tag's kitsune/release.json, no build required")
    args = parser.parse_args()
    try:
        verify(args.apk, args.expected_cert, args.published)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        print(f"Проверка APK не пройдена — {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
