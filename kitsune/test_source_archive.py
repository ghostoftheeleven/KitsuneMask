"""Reproduce a source release without hosting a remote or touching real keys."""

from contextlib import redirect_stdout
import io
from pathlib import Path
import tarfile
import tempfile
import unittest

if __package__:
    from .source_archive import git, pack
else:
    from source_archive import git, pack


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="archive test ")
        self.addCleanup(temp.cleanup)
        self.out = Path(temp.name).resolve()
        self.repo = self.out / "project"
        self.module = self.repo / "native library"
        for root in (self.repo, self.module):
            root.mkdir()
            git(root, "init", "--template=", "-qb", "test")
            git(root, "config", "user.name", "Fixture")
            git(root, "config", "user.email", "fixture@example.invalid")
        (self.repo / "kitsune").mkdir()
        (self.repo / "kitsune/release.json").write_text('{"file":"Kitsune-Mask-1.2.apk"}')
        (self.repo / "entry").write_bytes(b"tracked\n")
        git(self.repo, "add", "--chmod=+x", "entry")
        git(self.repo, "add", "kitsune")
        (self.module / "library").write_bytes(b"pinned\0")
        git(self.module, "add", "library")
        git(self.module, "commit", "-qm", "pin")
        pin = git(self.module, "rev-parse", "HEAD")[1]
        git(self.repo, "update-index", "--add", "--cacheinfo", "160000", pin, self.module.name)
        git(self.repo, "commit", "-qm", "release")
        self.target = self.out / "Kitsune-Mask-1.2-source.tar.gz"

    def export(self, out=None):
        with redirect_stdout(io.StringIO()):
            return pack(self.repo, "HEAD", out or self.out)

    def test_pins_ignore_later_commits_worktree_and_untracked_files(self):
        first = self.export()
        (self.repo / "entry").write_text("modified")
        (self.repo / "local.properties").write_text("local")
        (self.module / "library").write_text("other revision")
        git(self.module, "commit", "-qam", "changed")
        with self.assertRaises(FileExistsError):
            self.export()
        second = self.out / "again"
        second.mkdir()
        self.assertEqual(first.read_bytes(), self.export(second).read_bytes())
        with tarfile.open(first) as archive:
            prefix = "Kitsune-Mask-1.2/"
            self.assertEqual(len(archive.getmembers()), 3)
            self.assertEqual(archive.getmember(prefix + "entry").mode, 0o755)
            self.assertEqual(archive.extractfile(prefix + "entry").read(), b"tracked\n")
            path = prefix + "native library/library"
            self.assertEqual(archive.extractfile(path).read(), b"pinned\0")

    def test_incomplete_checkout_leaves_no_partial_archive(self):
        self.module.rename(self.out / "detached")
        self.module.mkdir()
        with self.assertRaises(ValueError):
            self.export()
        self.assertFalse(self.target.exists())

    def test_reject_external_symlink_and_tracked_signing_inputs(self):
        for name in ("external", "release.prop", "keystore.p12"):
            with self.subTest(name=name):
                path = self.repo / name
                if name == "external":
                    path.symlink_to("../sibling")
                else:
                    path.write_text("fixture")
                git(self.repo, "add", name)
                git(self.repo, "commit", "-qm", name)
                with self.assertRaises(ValueError):
                    self.export()
                self.assertFalse(self.target.exists())
                git(self.repo, "rm", name)
                git(self.repo, "commit", "-qm", "remove")
