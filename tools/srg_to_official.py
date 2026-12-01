# -*- coding: utf-8 -*-
"""把反编译（SRG 名）源码里的 m_xxx_ / f_xxx_ 标识符换成 official 名。

规则：
- 只在**代码区**替换：跳过字符串、字符字面量、行注释、块注释。
- 字符串里的 SRG 名**故意保留**：mixin 注解与 ObfuscationReflectionHelper 都需要 SRG。
用法: python tools/srg_to_official.py <tsrg> <src-root>
"""
import os
import re
import sys

TOKEN = re.compile(r"\b([mf]_\d+_)\b")


def parse_tsrg(path):
    m_map, f_map = {}, {}
    with open(path, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            if not line.startswith("\t") or line.startswith("\t\t"):
                continue
            parts = line.rstrip("\n").split()
            if len(parts) < 2:
                continue
            srg = parts[0]
            if len(parts) >= 3 and parts[1].startswith("("):
                m_map.setdefault(srg, parts[2])
            elif len(parts) == 2:
                f_map.setdefault(srg, parts[1])
    return m_map, f_map


def rewrite(text, m_map, f_map):
    out = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' or c == "'":
            quote = c
            out.append(c)
            i += 1
            while i < n:
                out.append(text[i])
                if text[i] == "\\" and i + 1 < n:
                    out.append(text[i + 1])
                    i += 2
                    continue
                if text[i] == quote:
                    i += 1
                    break
                i += 1
            continue
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            out.append(text[i:j])
            i = j
            continue
        if text.startswith("/*", i):
            j = text.find("*/", i + 2)
            j = n if j < 0 else j + 2
            out.append(text[i:j])
            i = j
            continue
        m = TOKEN.match(text, i)
        if m:
            tok = m.group(1)
            rep = m_map.get(tok) if tok.startswith("m_") else f_map.get(tok)
            out.append(rep if rep else tok)
            i = m.end()
            continue
        out.append(c)
        i += 1
    return "".join(out)


def main():
    tsrg, root = sys.argv[1], sys.argv[2]
    m_map, f_map = parse_tsrg(tsrg)
    print(f"mapping: methods={len(m_map)} fields={len(f_map)}")
    files = changed = 0
    unresolved = set()
    for dirpath, _, names in os.walk(root):
        for name in names:
            if not name.endswith(".java"):
                continue
            p = os.path.join(dirpath, name)
            src = open(p, encoding="utf-8", errors="replace").read()
            for tok in TOKEN.findall(src):
                ok = (tok in m_map) if tok.startswith("m_") else (tok in f_map)
                if not ok:
                    unresolved.add(tok)
            new = rewrite(src, m_map, f_map)
            files += 1
            if new != src:
                open(p, "w", encoding="utf-8").write(new)
                changed += 1
    print(f"files={files} changed={changed}")
    if unresolved:
        print("unresolved tokens:", len(unresolved), sorted(unresolved)[:20])


if __name__ == "__main__":
    main()
