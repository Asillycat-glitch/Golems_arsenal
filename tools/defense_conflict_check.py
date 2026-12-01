# -*- coding: utf-8 -*-
"""检查 defense/generic-t1 worktree 里是否已经有本会话新增功能的等价实现（冲突面）。"""
import os
import re
import sys

W = r"D:\编程文件\Asillycat's mod\1.20.1\golems_arsenal-generic"
SRC = os.path.join(W, "src", "main", "java")

QUERIES = {
    "敌方目标判定(isAlliedTo)": r"isAlliedTo|m_7307_",
    "运动复位(deltaMovement/navigation)": r"setDeltaMovement|getNavigation|m_20256_|m_21573_",
    "NBT 身份键(persistentData)": r"persistentData|toaru_birth|CustomBossIdentity|putUUID",
    "存档清洗(SavedData)": r"getDataStorage|SavedData|m_8895_",
    "字段影子(BlindFieldShadow)": r"BlindFieldShadow",
    "raw 同步(RawHealthSync)": r"RawHealthSync|resync",
    "DataItem 登记": r"onProtectedDataItem|protectDataItem|PROTECTED_DATA_ITEMS",
    "批量/熔断(BULK)": r"BULK|bulk|threshold",
    "diag 实现": r"diag\(|writeBypass|rawSync",
    "每 tick 全量遍历(liveSnapshot)": r"liveSnapshot\(\)",
    "死亡动画/可见性": r"deathTime|VisibilityGuard|setInvisible",
}


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    files = []
    for dp, _, fns in os.walk(SRC):
        for fn in fns:
            if fn.endswith(".java"):
                files.append(os.path.join(dp, fn))
    print(f"defense worktree java 文件数: {len(files)}\n")
    for label, pat in QUERIES.items():
        rx = re.compile(pat)
        hits = []
        for p in files:
            try:
                t = open(p, encoding="utf-8", errors="replace").read()
            except OSError:
                continue
            if rx.search(t):
                n = len(rx.findall(t))
                hits.append((n, os.path.relpath(p, W)))
        hits.sort(reverse=True)
        total = sum(n for n, _ in hits)
        print(f"== {label}: {len(hits)} 文件 / {total} 次")
        for n, rel in hits[:4]:
            print(f"   {n:4d}  {rel}")
    # 现有 mixin 目标类清单
    mj = os.path.join(W, "src", "main", "resources", "golems_arsenal.mixins.json")
    import json
    d = json.load(open(mj, encoding="utf-8"))
    print(f"\n现有 mixin 条目: {len(d.get('mixins', []))} + client {len(d.get('client', []))}")
    print("含 Entity/Player/Level 的条目:",
          [m for m in d.get("mixins", []) + d.get("client", []) if any(k in m for k in ("Entity", "Level", "Player"))][:20])


if __name__ == "__main__":
    main()
