"""Read-only preflight for a Magisk release. Requires Python 3.8+ and Git 2.38+."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[1]
LATEST = "https://api.github.com/repos/topjohnwu/Magisk/releases/latest"
UPSTREAM = "https://github.com/topjohnwu/Magisk.git"


def git_environment():
    # Isolate object writes, refs and index even when launched by a Git hook.
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(
        GIT_OPTIONAL_LOCKS="0", GIT_TERMINAL_PROMPT="0", GIT_NO_LAZY_FETCH="1",
        GIT_NO_REPLACE_OBJECTS="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1",
    )
    return env


def git(repo, *args, allowed=(0,)):
    result = subprocess.run(
        ["git", "-c", "core.fsmonitor=false", *args], cwd=repo, env=git_environment(),
        capture_output=True, timeout=180,
    )
    if result.returncode not in allowed:
        raise ValueError(result.stderr.decode(errors="replace").strip() or args[0])
    return result.returncode, os.fsdecode(result.stdout).rstrip("\n")


def tag_ref(tag):
    if not isinstance(tag, str) or not re.fullmatch(r"v[0-9]+(?:\.[0-9]+){1,2}", tag):
        raise ValueError(f"Ожидался тег Magisk вида v31.1, получен {tag!r}")
    return f"refs/tags/{tag}"


def resolve(repo, ref):
    return git(repo, "rev-parse", "--verify", "--quiet", ref + "^{commit}", allowed=(0, 1))[1]


def names(output):
    return set(output.split("\0")) - {""}


def changed(repo, start, end):
    return names(git(repo, "diff", "--no-renames", "--name-only", "-z", start, end, "--")[1])


def local_changes(repo):
    staged = git(repo, "diff", "--cached", "--no-renames", "--name-only", "-z", "HEAD", "--")[1]
    edited = git(repo, "ls-files", "--modified", "-z")[1]
    new = git(repo, "ls-files", "--others", "--exclude-standard", "-z")[1]
    return names(staged) | names(edited) | names(new)


def overlaps(local, incoming):
    # A new upstream file may also replace a directory, or vice versa.
    def parents(path):
        return {part.as_posix() for part in Path(path).parents}

    occupied = incoming | {p for path in incoming for p in parents(path)}
    return {p for p in local if p.rstrip("/") in occupied or parents(p) & incoming}


def show(label, paths):
    print(f"{label} — {len(paths)}")
    for path in sorted(paths):
        print(f"  {path!r}")


def check(repo, tag=None, latest=False):
    pin = json.loads((repo / "kitsune/upstream.json").read_text(encoding="utf-8"))
    base = resolve(repo, tag_ref(pin["tag"]))
    if not base or base != pin["commit"]:
        raise ValueError("Локальный базовый тег отсутствует или не совпадает с upstream.json")
    head = resolve(repo, "HEAD")
    if not head or git(repo, "merge-base", "--is-ancestor", base, head, allowed=(0, 1))[0]:
        raise ValueError("HEAD не содержит закреплённую базу Magisk. Проверьте ветку и полноту истории")
    if latest:
        with urlopen(LATEST, timeout=20) as response:
            tag = json.load(response)["tag_name"]
    ref = tag_ref(tag if tag is not None else pin["tag"])
    local_tag = resolve(repo, ref)

    with tempfile.TemporaryDirectory(prefix="kitsune-check-") as tmp:
        scratch = Path(tmp)
        git(scratch, "init", "--bare", "--template=", "-q")
        objects = git(repo, "rev-parse", "--path-format=absolute", "--git-path", "objects")[1]
        (scratch / "objects/info/alternates").write_bytes(os.fsencode(objects) + b"\n")
        target = local_tag
        if latest:
            git(scratch, "fetch", "--no-tags", "--no-recurse-submodules", UPSTREAM, f"{ref}:{ref}")
            target = resolve(scratch, ref)
            if local_tag and local_tag != target:
                raise ValueError(f"Тег {tag} на GitHub отличается от локального")
        if not target:
            raise ValueError(f"Отсутствует локальный тег {tag}. Для последнего релиза есть --latest")
        if git(scratch, "merge-base", "--is-ancestor", base, target, allowed=(0, 1))[0]:
            raise ValueError("Выбранный релиз не продолжает закреплённую историю Magisk")

        print(f"База {pin['tag']} {base[:12]} · HEAD {head[:12]} · Magisk {tag or pin['tag']} {target}")
        common = git(scratch, "merge-base", head, target)[1]
        incoming = changed(scratch, common, target)
        fork = changed(scratch, common, head)
        count = git(scratch, "rev-list", "--count", f"{head}..{target}")[1]
        print(f"Новых коммитов Magisk — {count}, изменённых путей — {len(incoming)}")
        rc, output = git(
            scratch, "merge-tree", "--write-tree", "--name-only", "--no-messages",
            "-z", head, target, allowed=(0, 1),
        )
        tree, _, conflicts = output.partition("\0")
        show("Конфликты Git для HEAD", names(conflicts))
        show("Обе ветки меняли эти пути", fork & incoming)
        dirty = local_changes(repo)
        # A merge may move upstream edits to paths renamed in the fork.
        affected = incoming | changed(scratch, head, tree)
        risky = overlaps(dirty, affected)
        print(f"Незакоммиченных путей вне пробного слияния — {len(dirty)}")
        show("Пересечения с незакоммиченными изменениями", risky)
        ignored = git(
            repo, "ls-files", "--others", "--ignored", "--exclude-standard", "--directory", "-z"
        )[1]
        ignored_risk = overlaps(names(ignored), affected)
        show("Пересечения с игнорируемыми путями", ignored_risk)
        return 1 if rc or risky or ignored_risk else 0


def main():
    parser = argparse.ArgumentParser(description="Проверка обновления Kitsune без изменения веток")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("tag", nargs="?", help="Локальный тег Magisk (по умолчанию закреплённый)")
    source.add_argument("--latest", action="store_true", help="Последний стабильный релиз GitHub")
    args = parser.parse_args()
    try:
        return check(ROOT, args.tag, args.latest)
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as error:
        print(f"Ошибка проверки — {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
