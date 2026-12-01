# -*- coding: utf-8 -*-
"""在整个仓库里核对某些"防御类/命令"到底存不存在（源码 / git 历史）。

用法: python tools/find_defense_symbols.py
排除：.git、build/（含 recover-1130 反编译产物）、run/
"""
import os
import subprocess
import sys

ROOT = r"D:\编程文件\Asillycat's mod\1.20.1\golems_arsenal"
SKIP_DIRS = {".git", "run", "logs", "build"}

SYMBOLS = [
    "WorldIndexGuard", "DataWriteGuard", "ProtectedEntityPolicy", "BlindFieldShadow",
    "SoulRegistry", "TrackKeeper", "SoulAuthority", "GolemSoul", "SealedFloat", "TechScan",
    "Diag", "ToaruProbe", "isProtectedForContainer", "consumeClientRemoval",
    "CompoundTagUuidGuardMixin", "SynchedDataGuardMixin", "ClientLevelRemoveGuardMixin",
    "LivingEntityClientDeathGuardMixin", "ClientboundSetEntityDataGuardMixin",
]


def walk_java():
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            if fn.endswith(".java"):
                yield os.path.join(dirpath, fn)


def git(*args):
    try:
        out = subprocess.run(["git", "-C", ROOT, *args], capture_output=True, text=True,
                             encoding="utf-8", errors="replace", timeout=120)
        return out.stdout.strip()
    except Exception as exc:
        return f"<git error {exc}>"


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    files = list(walk_java())
    print(f"仓库内 .java（排除 .git/build/run）: {len(files)} 个\n")
    text_cache = {}
    for path in files:
        try:
            text_cache[path] = open(path, encoding="utf-8", errors="replace").read()
        except OSError:
            pass

    print(f"{'符号':32s} {'源码命中':>8s}  位置")
    print("-" * 100)
    for sym in SYMBOLS:
        hits = [p for p, t in text_cache.items() if sym in t]
        where = ", ".join(os.path.relpath(h, ROOT) for h in hits[:3])
        if len(hits) > 3:
            where += f" …(+{len(hits) - 3})"
        print(f"{sym:32s} {len(hits):>8d}  {where}")

    print("\n== git 历史里是否出现过（git log -S）==")
    for sym in SYMBOLS:
        out = git("log", "--all", "--oneline", "-S" + sym, "--", "*.java")
        print(f"{sym:32s} {'YES' if out else 'no '}  {out.splitlines()[0][:70] if out else ''}")

    print("\n== 分支 / stash ==")
    print(git("branch", "-a") or "<none>")
    print(git("stash", "list") or "<no stash>")


if __name__ == "__main__":
    main()
