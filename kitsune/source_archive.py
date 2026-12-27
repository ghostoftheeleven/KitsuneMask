"""Export committed sources and their exact submodule revisions without checkout."""

import argparse
import gzip
from hashlib import sha256
import io
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import subprocess
import tarfile

if __package__:
    from .upstream import ROOT, git, git_environment
else:
    from upstream import ROOT, git, git_environment


def sources(repo, revision, prefix=""):
    if repo.resolve() != repo or Path(git(repo, "rev-parse", "--show-toplevel")[1]) != repo:
        raise ValueError(f"Missing or redirected checkout: {repo}")
    listing = git(repo, "ls-tree", "-rz", "--full-tree", revision)[1]
    blobs, modules = [], []
    for line in listing.split("\0"):
        if not line:
            continue
        meta, path = line.split("\t", 1)
        mode, kind, oid = meta.split()
        name = prefix + path
        if (path.startswith("/") or "\\" in path or
                set(PurePosixPath(name).parts) & {"..", ".git", ".kitsune-signing"} or
                name.endswith((".p12", ".pfx", ".keystore", ".jks", ".apk")) or
                posixpath.basename(name) in {"release.prop", "local.properties"}):
            raise ValueError(f"Unexpected source path: {name}")
        if (mode, kind) == ("160000", "commit"):
            modules.append((path, oid))
        elif kind == "blob" and mode in ("100644", "100755", "120000"):
            blobs.append((name, mode, oid))
        else:
            raise ValueError(f"Unknown Git entry: {name}")

    with subprocess.Popen(
        ["git", "cat-file", "--batch"], cwd=repo, env=git_environment(),
        stdin=subprocess.PIPE, stdout=subprocess.PIPE,
    ) as reader:
        for name, mode, oid in blobs:
            reader.stdin.write(oid.encode("ascii") + b"\n")
            reader.stdin.flush()
            actual, kind, size = reader.stdout.readline().split()
            if actual.decode("ascii") != oid or kind != b"blob":
                raise ValueError(f"Missing Git blob: {name}")
            data = reader.stdout.read(int(size))
            if len(data) != int(size) or reader.stdout.read(1) != b"\n":
                raise ValueError(f"Incomplete Git blob: {name}")
            yield name, mode, data
    if reader.returncode:
        raise ValueError(f"Cannot read Git objects from {repo}")
    for path, oid in modules:
        yield from sources(repo / path, oid, prefix + path + "/")


def write_sources(stream, repo, commit, prefix):
    timestamp = int(git(repo, "show", "-s", "--format=%ct", commit)[1])
    count = 0
    with gzip.GzipFile(filename="", fileobj=stream, mode="wb", mtime=0, compresslevel=8) as compressed, \
            tarfile.open(mode="w|", fileobj=compressed, format=tarfile.PAX_FORMAT) as archive:
        for path, mode, data in sources(repo, commit):
            entry = tarfile.TarInfo(prefix + "/" + path)
            entry.mtime = timestamp
            if mode == "120000":
                target = data.decode("utf-8")
                dest = posixpath.normpath(posixpath.join(posixpath.dirname(path), target))
                if dest.startswith(("/", "../")) or dest == ".." or "\\" in target:
                    raise ValueError(f"External symlink: {path}")
                entry.type = tarfile.SYMTYPE
                entry.linkname = target
                entry.mode = 0o777
                archive.addfile(entry)
            else:
                entry.mode = int(mode, 8) & 0o777
                entry.size = len(data)
                archive.addfile(entry, io.BytesIO(data))
            count += 1
    return count


def pack(repo, ref, out):
    commit = git(repo, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}")[1]
    meta = json.loads(git(repo, "show", commit + ":kitsune/release.json")[1])
    if not re.fullmatch(r"Kitsune-Mask-[0-9A-Za-z.-]+\.apk", meta["file"]):
        raise ValueError("Unexpected release filename")
    prefix = meta["file"][:-4]
    target = out / (prefix + "-source.tar.gz")
    with target.open("xb") as output:
        try:
            count = write_sources(output, repo, commit, prefix)
            output.flush()
        except BaseException:
            output.close()
            target.unlink()
            raise
    print(f"{commit}  {count} files")
    print(f"{sha256(target.read_bytes()).hexdigest()}  {target.name}")
    return target


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path, help="Existing output directory")
    parser.add_argument("--ref", default="HEAD", help="Release commit or tag")
    args = parser.parse_args()
    try:
        pack(ROOT, args.ref, args.out)
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        parser.exit(1, f"{error}\n")
