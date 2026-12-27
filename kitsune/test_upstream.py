"""Offline tests using disposable, locally authored Git histories."""

from contextlib import redirect_stdout
from io import BytesIO, StringIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

if __package__:
    from . import upstream
else:
    import upstream


class UpstreamTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="kitsune test ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.git("init", "--template=", "-q", "-b", "kitsune")
        # Do not race a background maintenance.lock in snapshot assertions.
        self.git("config", "maintenance.auto", "false")
        self.git("config", "user.name", "Fixture")
        self.git("config", "user.email", "fixture@example.invalid")
        self.commit("app settings", "base")
        self.base = self.git("rev-parse", "HEAD")
        self.git("tag", "v31.1")
        (self.root / "kitsune").mkdir()
        (self.root / "kitsune/upstream.json").write_text(json.dumps({
            "tag": "v31.1", "commit": self.base,
        }))

    def git(self, *args):
        return upstream.git(self.root, *args)[1]

    def commit(self, path, text):
        (self.root / path).write_text(text)
        self.git("add", "--", path)
        self.git("commit", "-qm", text)

    def release(self, path="app settings"):
        self.git("switch", "-qc", "official", "v31.1")
        self.commit(path, "upstream")
        self.git("tag", "-a", "v31.2", "-m", "release")
        self.git("switch", "-q", "kitsune")

    def snapshot(self):
        return {p.relative_to(self.root): p.read_bytes()
                for p in self.root.rglob("*") if p.is_file()}

    def preview(self, expected, **kwargs):
        before = self.snapshot()
        out = StringIO()
        with redirect_stdout(out):
            self.assertEqual(upstream.check(self.root, **kwargs), expected)
        self.assertEqual(before, self.snapshot(), "Preflight changed the original repository")
        return out.getvalue()

    def test_base_and_clean_update(self):
        self.assertIn("коммитов Magisk — 0", self.preview(0))
        self.release()
        self.commit("fork", "independent")
        self.assertIn("коммитов Magisk — 1", self.preview(0, tag="v31.2"))

    def test_conflict(self):
        self.release()
        self.commit("app settings", "changed locally")
        out = self.preview(1, tag="v31.2")
        self.assertIn("Конфликты Git для HEAD — 1", out)
        self.assertIn("'app settings'", out)

    def test_dirty_and_staged(self):
        self.release()
        local = self.root / "app settings"
        local.write_text("pending")
        self.assertIn("'app settings'", self.preview(1, tag="v31.2"))
        self.git("add", "--", local.name)
        local.write_text("base")  # diff HEAD alone now misses the staged version.
        self.assertIn("'app settings'", self.preview(1, tag="v31.2"))

    def test_untracked_directory_collision(self):
        self.release("assets")
        (self.root / "assets").mkdir()
        (self.root / "assets/local").write_text("private")
        self.assertIn("'assets/local'", self.preview(1, tag="v31.2"))

    def test_ignored_collision(self):
        self.release("config.prop")
        (self.root / ".gitignore").write_text("config.prop\n")
        (self.root / "config.prop").write_text("local-only")
        self.assertIn("игнорируемыми путями — 1", self.preview(1, tag="v31.2"))

    def test_tampered_tag_and_non_release(self):
        self.release()
        with self.assertRaisesRegex(ValueError, "Ожидался тег"):
            upstream.check(self.root, "HEAD")
        with self.assertRaisesRegex(ValueError, "Отсутствует локальный"):
            upstream.check(self.root, "v32.0")
        self.git("tag", "-f", "v31.1", "official")
        with self.assertRaisesRegex(ValueError, "не совпадает"):
            upstream.check(self.root)

    def test_unrelated_history(self):
        self.git("switch", "--orphan", "other")
        self.commit("other", "orphan")
        self.git("tag", "v32.0")
        with self.assertRaisesRegex(ValueError, "HEAD не содержит"):
            upstream.check(self.root)
        self.git("switch", "-q", "kitsune")
        with self.assertRaisesRegex(ValueError, "не продолжает"):
            upstream.check(self.root, "v32.0")

    def test_latest_fetch_is_isolated_and_checks_tag(self):
        self.release()
        remote = self.root / "fixture.git"
        self.git("clone", "--bare", "--no-local", ".", str(remote))
        self.git("tag", "-d", "v31.2")
        with patch.object(upstream, "UPSTREAM", remote.as_uri()), patch.object(
            upstream, "urlopen", side_effect=lambda *a, **kw: BytesIO(b'{"tag_name":"v31.2"}')
        ):
            self.assertIn("Magisk v31.2", self.preview(0, latest=True))
            self.git("tag", "v31.2", "HEAD")
            with self.assertRaisesRegex(ValueError, "отличается от локального"):
                upstream.check(self.root, latest=True)


if __name__ == "__main__":
    unittest.main()
