# -*- coding: utf-8 -*-
"""对 R1-R8 做一次落地审计：在 mod 源码与 jar 回收码里找对应实现。

用法: python tools/audit_coverage.py
"""
import os
import re
import sys
from collections import Counter

SRC = "src/main/java"
JAR = "build/recover-1130/src"

# (规则, 说明, 正则)
RULES = [
    ("R1", "身份清洗：persistentData / NBT 里的 UUID 键", r"persistentData|putUUID|isProtectedUuid|scrubSpawnTag|getPersistentData"),
    ("R1b", "NBT 键级门（put/remove 白名单）", r"NBT-UUID-DENIED|NBT-KEY-DENIED|CompoundTagUuidGuard"),
    ("R2", "标记归一：实体布尔/计数字段复位", r"revivedFields|isAddedToWorld|f_20890_|f_20919_|f_146795_|removalReason"),
    ("R3", "存档清洗：SavedData 里的 UUID", r"SavedData|getDataStorage|DimensionDataStorage|m_8895_"),
    ("R4", "容器/tick 对称自愈", r"reindex|readded|tickingRestored|watchIndex|EntityTickList|entityTickList"),
    ("R5", "守卫类自保护", r"armSelfPin|SelfGuard|isNeutral|OWN_PREFIXES|pinToHead"),
    ("R6", "客户端网络语义过滤", r"Clientbound|ClientCustomPayload|ClientLevel|client_remove_blocked|DATAWRITE-DENIED"),
    ("R7", "运动/状态复位", r"setDeltaMovement|m_20256_|getNavigation|m_21573_|addEffect|removeEffect"),
    ("R8", "批量熔断", r"BULK|bulk|rateLimit|rate_limit|budget|perTick|per_tick"),
    ("M9", "引用型容器清扫", r"WeakHashMap|WeakReference|IdentityHashMap|ReferenceQueue"),
]


def scan(root):
    out = {}
    for dirpath, _, files in os.walk(root):
        for fn in files:
            if not fn.endswith(".java"):
                continue
            p = os.path.join(dirpath, fn)
            try:
                t = open(p, encoding="utf-8", errors="replace").read()
            except OSError:
                continue
            out[p] = t
    return out


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    src = scan(SRC)
    jar = scan(JAR)
    print("| 规则 | 说明 | src 命中 | jar 命中 | 主要落点（src） |")
    print("|---|---|---|---|---|")
    for rule, desc, pat in RULES:
        rx = re.compile(pat)
        s_hits = {p: len(rx.findall(t)) for p, t in src.items() if rx.search(t)}
        j_hits = {p: len(rx.findall(t)) for p, t in jar.items() if rx.search(t)}
        top = sorted(s_hits.items(), key=lambda kv: -kv[1])[:4]
        names = ", ".join("`{}`".format(os.path.basename(p)[:-5]) for p, _ in top) or "—"
        print("| {} | {} | {} | {} | {} |".format(
            rule, desc, sum(s_hits.values()), sum(j_hits.values()), names))
    print()
    print("## 只在 jar 侧命中的类（说明源码缺这部分）")
    for rule, desc, pat in RULES:
        rx = re.compile(pat)
        s_names = {os.path.basename(p)[:-5] for p, t in src.items() if rx.search(t)}
        j_only = sorted({os.path.basename(p)[:-5] for p, t in jar.items() if rx.search(t)} - s_names)
        if j_only:
            print("- **{}**：{}".format(rule, ", ".join("`{}`".format(n) for n in j_only[:12])))


if __name__ == "__main__":
    main()
