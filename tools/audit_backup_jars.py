# -*- coding: utf-8 -*-
"""分析 mods-backup 里的 jar：按"命名 + 内容标记"归类，推断是哪套源码/哪条命令构建的。"""
import os
import re
import sys
import zipfile
from collections import defaultdict

BACKUP = r"D:\我自己的包\.minecraft\versions\1.20.1-Forge_47.4.20\mods-backup"

MARKERS = {
    "worldIndex": "a_silly_cat/golems_arsenal/guard/index/WorldIndexGuard.class",
    "blindField": "a_silly_cat/golems_arsenal/guard/field/BlindFieldShadow.class",
    "dataWrite": "a_silly_cat/golems_arsenal/guard/sanctuary/DataWriteGuard.class",
    "policy": "a_silly_cat/golems_arsenal/guard/ProtectedEntityPolicy.class",
    "diag": "a_silly_cat/golems_arsenal/guard/sanctuary/Diag.class",
    "probe": "a_silly_cat/golems_arsenal/guard/sanctuary/ToaruProbe.class",
    "testbench": "a_silly_cat/golems_arsenal/testbench/TestbenchCommands.class",
    "flagguard": "a_silly_cat/golems_arsenal/guard/sanctuary/FlagGuard.class",
}


def family(name):
    if "-testbench" in name:
        return "testbench 构建（-Ptestbench）"
    if "c2c3-forceregister" in name:
        return "c2c3-forceregister（旧定制构建）"
    if "c2c3-" in name:
        return "c2c3-*（旧定制构建，feature 分支快照）"
    if name.startswith("golems_arsenal-0.3.jar"):
        return "正式构建（gradlew build）"
    return "其它"


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    files = sorted(os.listdir(BACKUP))
    jars = [f for f in files if f.endswith(".jar") or ".jar.bak" in f]
    print(f"备份目录 jar 数: {len(jars)}\n")
    groups = defaultdict(list)
    for f in jars:
        p = os.path.join(BACKUP, f)
        size = os.path.getsize(p)
        marks = {}
        manifest = ""
        agent = -1
        try:
            with zipfile.ZipFile(p) as z:
                names = set(z.namelist())
                for k, target in MARKERS.items():
                    marks[k] = target in names
                if "META-INF/MANIFEST.MF" in names:
                    manifest = z.read("META-INF/MANIFEST.MF").decode("utf-8", "replace")
                if "sanctuary-agent.jar" in names:
                    agent = z.getinfo("sanctuary-agent.jar").file_size
        except Exception as exc:
            marks["error"] = str(exc)
        groups[family(f)].append((f, size, marks, manifest, agent))

    for fam, items in groups.items():
        sizes = sorted(i[1] for i in items)
        print(f"== {fam}: {len(items)} 个，大小 {sizes[0]}..{sizes[-1]} B")
        counts = defaultdict(int)
        for _, _, marks, _, _ in items:
            for k, v in marks.items():
                if v:
                    counts[k] += 1
        print("   标记命中数:", dict(sorted(counts.items())))
        agents = sorted({i[4] for i in items if i[4] > 0})
        print("   agent jar 大小:", agents)
        for name, size, _, manifest, _ in items[:3]:
            mv = re.search(r"Implementation-Version:\s*(\S+)", manifest)
            print(f"   例: {name} ({size} B, manifest={mv.group(1) if mv else '?'})")
        print()


if __name__ == "__main__":
    main()
