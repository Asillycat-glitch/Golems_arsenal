# -*- coding: utf-8 -*-
"""列出两份 GuardCommand 里的命令字面量（判断重建版是否缺子命令）。"""
import re
import sys

FILES = {
    "tree": "src/main/java/a_silly_cat/golems_arsenal/base/command/GuardCommand.java",
    "jar ": "build/recover-1130/src/a_silly_cat/golems_arsenal/base/command/GuardCommand.java",
}

PAT = re.compile(r'literal\("([^"]+)"')


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    sets = {}
    for label, path in FILES.items():
        try:
            text = open(path, encoding="utf-8", errors="replace").read()
        except OSError as exc:
            print(label, "MISSING", exc)
            continue
        toks = sorted(set(PAT.findall(text)))
        sets[label] = set(toks)
        print(label, len(toks), toks)
    a, b = sets.get("tree", set()), sets.get("jar ", set())
    print("仅在 jar 旧版:", sorted(b - a))
    print("仅在 tree     :", sorted(a - b))


if __name__ == "__main__":
    main()
