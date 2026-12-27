"""Inspect an offline Kitsune 27001 copy. Never connects to a device."""

import argparse
from contextlib import closing
from itertools import zip_longest
import os
from pathlib import Path
import shutil
import sqlite3
import sys
import tempfile


class Rejected(Exception):
    """Only fixed, non-sensitive messages may be shown to the user."""


# Kitsune 27001, native/src/core/db.cpp. The last field is the PK position.
PROCESS_COLUMNS = (("package_name", "TEXT", 1), ("process", "TEXT", 2))
SCHEMA = {
    "policies": (("uid", "INT", 1), ("policy", "INT", 0), ("until", "INT", 0),
                 ("logging", "INT", 0), ("notification", "INT", 0)),
    "settings": (("key", "TEXT", 1), ("value", "INT", 0)),
    "strings": (("key", "TEXT", 1), ("value", "TEXT", 0)),
    "denylist": PROCESS_COLUMNS,
    "hidelist": PROCESS_COLUMNS,
    "sulist": PROCESS_COLUMNS,
}
SIDECARS = ("-wal", "-shm", "-journal")


def check_standalone(path):
    if any(os.path.lexists(str(path) + suffix) for suffix in SIDECARS):
        raise Rejected("Обнаружены служебные файлы SQLite. Нужна автономная копия базы.")


def validate(db, version):
    if db.execute("PRAGMA user_version").fetchone()[0] != version:
        raise Rejected("Неверная версия схемы. Для ввода требуется Kitsune v12.")
    tables = set(SCHEMA)
    if version == 13:
        tables.remove("strings")
    # Exclude only auto-indexes created by primary keys. Do not execute user SQL.
    objects = db.execute("SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL")
    observed = set()
    for kind, name, sql in objects:
        if kind != "table" or not sql.upper().startswith("CREATE TABLE "):
            raise Rejected("Обнаружены нетипичные объекты SQLite.")
        observed.add(name)
    if observed != tables:
        raise Rejected("Набор таблиц отличается от ожидаемого для Kitsune.")
    for table in tables:
        columns = db.execute(f'PRAGMA table_xinfo("{table}")')
        if tuple((row[1], row[2].upper(), row[5]) for row in columns) != SCHEMA[table]:
            raise Rejected("Столбцы или первичные ключи не соответствуют схеме Kitsune.")
    if db.execute("PRAGMA integrity_check").fetchone() != ("ok",):
        raise Rejected("Нарушена целостность SQLite.")
    return tables


def compare(original, trial, tables):
    for table in tables:
        query = f'SELECT rowid, * FROM "{table}" ORDER BY rowid'
        rows = zip_longest(original.execute(query), trial.execute(query))
        if any(before != after for before, after in rows):
            raise Rejected("Данные после пробной операции не совпадают.")


def rehearse(original):
    with closing(sqlite3.connect(":memory:")) as trial:
        trial.execute("PRAGMA trusted_schema=OFF")
        trial.execute("PRAGMA temp_store=MEMORY")
        original.backup(trial)
        # Mirrors native/src/core/sqlite.cpp in Magisk v31.1.
        trial.execute("DROP TABLE IF EXISTS strings;")
        trial.execute("PRAGMA user_version=13")
        compare(original, trial, validate(trial, 13))
        # A version change alone cannot bring back the deleted table.
        original.backup(trial)
        compare(original, trial, validate(trial, 12))


def inspect(path, run_trial):
    uri = path.resolve().as_uri() + "?mode=ro&immutable=1"
    with closing(sqlite3.connect(uri, uri=True)) as db:
        db.execute("PRAGMA trusted_schema=OFF")
        db.execute("PRAGMA query_only=ON")
        db.execute("PRAGMA temp_store=MEMORY")
        validate(db, 12)
        if run_trial:
            rehearse(db)


def check(source, snapshot=None, run_trial=False):
    if source.is_symlink() or not source.is_file():
        raise Rejected("Требуется обычный файл автономной копии.")
    check_standalone(source)
    if snapshot is None:
        inspect(source, run_trial)
        return
    if snapshot.name.lower().endswith(SIDECARS):
        raise Rejected("Имя снимка совпадает с форматом служебного файла SQLite.")
    check_standalone(snapshot)
    if os.path.lexists(snapshot):
        raise Rejected("Файл снимка уже существует. Выберите новое имя.")
    inspect(source, False)
    # Publish only a complete, verified copy. link() never replaces another file,
    # even if a different process creates the destination during verification.
    with tempfile.TemporaryDirectory(dir=snapshot.parent) as tmp:
        with tempfile.NamedTemporaryFile(dir=tmp, delete=False) as out, source.open("rb") as src:
            stage = Path(out.name)
            shutil.copyfileobj(src, out)
            out.flush()
            os.fsync(out.fileno())
        inspect(stage, run_trial)
        with source.open("rb") as src, stage.open("rb") as copy:
            while True:
                block = src.read(65536)
                if block != copy.read(65536):
                    raise Rejected("Снимок не совпадает с исходной копией.")
                if not block:
                    break
        check_standalone(source)
        check_standalone(snapshot)
        try:
            os.link(stage, snapshot)
        except FileExistsError:
            raise Rejected("Файл снимка уже существует. Выберите новое имя.") from None


def main(argv=None):
    parser = argparse.ArgumentParser(description="Проверка локальной копии базы Kitsune 27001")
    parser.add_argument("source", type=Path, help="Автономная копия SQLite со схемой 12")
    parser.add_argument("--snapshot", type=Path, help="Новый файл для проверенного снимка v12")
    parser.add_argument("--rehearse", action="store_true", help="Проверить переход 12 → 13 → 12 в памяти")
    args = parser.parse_args(argv)
    try:
        check(args.source, args.snapshot, args.rehearse)
    except Rejected as error:
        print(f"Проверка остановлена — {error}", file=sys.stderr)
        return 1
    except (OSError, sqlite3.Error, UnicodeError, MemoryError):
        # SQLite errors may contain arbitrary text from schema objects.
        print("Ошибка проверки. Проверьте копию SQLite, доступ к файлам и свободное место.",
              file=sys.stderr)
        return 2
    print("Схема Kitsune v12 и целостность SQLite проверены.")
    print("Magisk 31.1 удаляет таблицу strings. Для отката нужна полная копия v12.")
    if args.rehearse:
        print("Переход 12 → 13 и восстановление v12 в памяти прошли проверку.")
    if args.snapshot:
        print("Проверенный снимок v12 сохранён. Он содержит конфиденциальные данные.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
