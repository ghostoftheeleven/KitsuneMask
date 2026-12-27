"""Synthetic, disposable Kitsune databases only."""

from contextlib import closing, redirect_stderr, redirect_stdout
from io import StringIO
import os
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import migration


FIXTURE = """
PRAGMA user_version=12;
CREATE TABLE policies (uid INT, policy INT, until INT, logging INT, notification INT, PRIMARY KEY(uid));
CREATE TABLE settings (key TEXT, value INT, PRIMARY KEY(key));
CREATE TABLE strings (key TEXT, value TEXT, PRIMARY KEY(key));
CREATE TABLE denylist (package_name TEXT, process TEXT, PRIMARY KEY(package_name, process));
CREATE TABLE hidelist (package_name TEXT, process TEXT, PRIMARY KEY(package_name, process));
CREATE TABLE sulist (package_name TEXT, process TEXT, PRIMARY KEY(package_name, process));
INSERT INTO strings VALUES ('example', 'private-value');
INSERT INTO policies VALUES (13579, 1, 0, 1, 1);
INSERT INTO settings VALUES ('su_biometric', 2);
INSERT INTO sulist VALUES ('example.private', 'example.private:sub');
INSERT INTO hidelist VALUES ('example.private', 'example.private:other');
"""


class MigrationTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="копия # ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.source = self.root / "source.db"
        self.snapshot = self.root / "snapshot.db"
        self.sql(FIXTURE)

    def sql(self, script):
        with closing(sqlite3.connect(self.source)) as db:
            db.executescript(script)

    def run_cli(self, *args, expected=0):
        before = self.source.read_bytes(), self.source.stat().st_mtime_ns
        out = StringIO()
        with redirect_stdout(out), redirect_stderr(out):
            code = migration.main([str(arg) for arg in (self.source, *args)])
        self.assertEqual(code, expected, out.getvalue())
        self.assertEqual(before, (self.source.read_bytes(), self.source.stat().st_mtime_ns))
        for secret in ("example.private", "13579", "private-value"):
            self.assertNotIn(secret, out.getvalue())
        return out.getvalue()

    def test_check_only(self):
        self.assertIn("v12", self.run_cli())
        self.assertEqual(list(self.root.iterdir()), [self.source])

    def test_trial_and_exact_private_snapshot(self):
        with patch.object(migration, "compare", wraps=migration.compare) as compare:
            self.run_cli("--snapshot", self.snapshot, "--rehearse")
        self.assertEqual(compare.call_count, 2)
        self.assertNotIn("strings", compare.call_args_list[0].args[2])
        self.assertIn("strings", compare.call_args_list[1].args[2])
        self.assertEqual(self.source.read_bytes(), self.snapshot.read_bytes())
        self.assertFalse(self.source.samefile(self.snapshot))
        if os.name == "posix":
            self.assertEqual(self.snapshot.stat().st_mode & 0o077, 0)
        migration.check(self.snapshot, run_trial=True)

    def test_trial_only_on_clean_16k_wal_copy(self):
        self.source.unlink()
        self.sql("PRAGMA page_size=16384; PRAGMA journal_mode=WAL;" + FIXTURE)
        self.run_cli("--rehearse")
        self.assertEqual(list(self.root.iterdir()), [self.source])

    def test_destination_created_during_validation(self):
        rehearse = migration.rehearse

        def race(original):
            self.snapshot.write_bytes(b"keep")
            rehearse(original)

        with patch.object(migration, "rehearse", side_effect=race):
            self.run_cli("--snapshot", self.snapshot, "--rehearse", expected=1)
        self.assertEqual(self.snapshot.read_bytes(), b"keep")

    def test_trial_detects_divergence_and_suppresses_snapshot(self):
        compare = migration.compare

        def altered(original, trial, tables):
            if "strings" in tables:
                trial.execute("DELETE FROM strings")
            compare(original, trial, tables)

        with patch.object(migration, "compare", side_effect=altered):
            self.run_cli("--snapshot", self.snapshot, "--rehearse", expected=1)
        self.assertEqual(list(self.root.iterdir()), [self.source])

    def test_never_replace_existing_snapshot_or_source(self):
        self.snapshot.write_bytes(b"keep")
        for target in self.snapshot, self.source:
            self.run_cli("--snapshot", target, expected=1)
        self.assertEqual(self.snapshot.read_bytes(), b"keep")

    def test_reject_foreign_schema_or_unsafe_objects(self):
        for change in (
            "PRAGMA user_version=13",
            "DROP TABLE sulist",
            "ALTER TABLE settings ADD COLUMN extra INT",
            "CREATE VIEW extra AS SELECT * FROM strings",
            "CREATE TRIGGER extra AFTER DELETE ON strings BEGIN DELETE FROM settings; END",
        ):
            with self.subTest(change=change):
                self.source.unlink()
                self.sql(FIXTURE + change)
                self.run_cli("--snapshot", self.snapshot, "--rehearse", expected=1)
                self.assertFalse(self.snapshot.exists())

    def test_reject_journals_at_source_or_destination(self):
        for base in self.source, self.snapshot:
            for suffix in ("-wal", "-shm", "-journal"):
                sidecar = Path(str(base) + suffix)
                sidecar.write_bytes(b"keep")
                self.run_cli("--snapshot", self.snapshot, expected=1)
                self.assertEqual(sidecar.read_bytes(), b"keep")
                self.assertFalse(self.snapshot.exists())
                sidecar.unlink()
        self.run_cli("--snapshot", str(self.source) + "-wal", expected=1)

    def test_corrupt_database(self):
        self.source.write_bytes(b"private-value" * 50)
        self.run_cli("--snapshot", self.snapshot, expected=2)
        self.assertEqual(list(self.root.iterdir()), [self.source])

    @unittest.skipUnless(os.name == "posix", "POSIX symlinks")
    def test_symlinks(self):
        link = self.root / "link.db"
        link.symlink_to(self.source)
        with self.assertRaises(migration.Rejected):
            migration.check(link)
        self.snapshot.symlink_to(self.root / "absent")
        self.run_cli("--snapshot", self.snapshot, expected=1)
        self.assertTrue(self.snapshot.is_symlink())
        self.assertFalse((self.root / "absent").exists())

    def test_migration_tracks_upstream(self):
        source = Path(__file__).resolve().parents[1] / "native/src/core/sqlite.cpp"
        text = source.read_text(encoding="utf-8")
        self.assertIn('#define DB_VERSION_STR "13"', text)
        self.assertIn('"DROP TABLE IF EXISTS strings;"', text.split("if (ver == 12) {")[1])
        self.assertIn('"PRAGMA user_version=" DB_VERSION_STR', text)


if __name__ == "__main__":
    unittest.main()
