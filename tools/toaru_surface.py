# -*- coding: utf-8 -*-
"""扫描 toaru 反编译源码，产出 @Mixin 目标 / 注入点 / 关键调用 的清单（Markdown）。

用法: python tools/toaru_surface.py <输出.md>
"""
import os
import re
import sys
from collections import Counter

ROOTS = [
    "_toaru_alive", "_toaru_death", "_toaru_g", "_toaru_g2", "_toaru_g2src", "_toaru_g3",
    "_toaru_g3src", "_toaru_g4", "_toaru_g4src", "_toaru_gsrc", "_toaru_mix", "_toaru_mx",
    "_toaru_mxsrc", "_toaru_mxsrc2", "_toaru_net", "_toaru_sel",
]

INJECT = [
    "@Inject", "@Redirect", "@ModifyVariable", "@ModifyArg", "@ModifyArgs", "@ModifyConstant",
    "@ModifyExpressionValue", "@WrapOperation", "@Overwrite", "@Accessor", "@Invoker",
]

KEYS = [
    "writeHealth", "writeHealthValue", "setHealth", "getHealth", "getMaxHealth", "DATA_HEALTH",
    "isHealthData", "forceZeroHealth", "terminatedHealth", "maintainTerminatedState",
    "setRemoved", "remove(", "discard", "kill(", "die(", "dropAllDeathLoot", "dropLoot",
    "onRemovedFromWorld", "assignValues", "setValue", "isDeadOrDying", "isAlive", "setPos",
    "tickIndex", "EntityTickList", "ClassInstanceMultiMap", "EntityLookup", "deathTime",
    "Clientbound", "ClientLevel", "removeEntity", "setHealthValue", "fullHealth",
]


def annotation_block(text, tag):
    """取出 tag 后面括号里的一段（粗略配平）。"""
    out = []
    for m in re.finditer(re.escape(tag) + r"\s*\(", text):
        i = m.end() - 1
        depth = 0
        for j in range(i, min(len(text), i + 1200)):
            c = text[j]
            if c == "(":
                depth += 1
            elif c == ")":
                depth -= 1
                if depth == 0:
                    out.append(text[i + 1:j])
                    break
    return out


def strings(block):
    return re.findall(r'"([^"]{1,120})"', block) + re.findall(r'value\s*=\s*"([^"]{1,120})"', block)


def classify(targets, methods, text):
    t = " ".join(targets).lower()
    m = " ".join(methods).lower()
    if "synchedentitydata" in t or "dataitem" in t:
        return "血量数据槽"
    if any(k in t for k in ("clientlevel", "clientpacketlistener", "clientpacket", "screen", "overlay", "render")):
        return "客户端呈现"
    if any(k in t for k in ("livingentity", "entity.class", "entity", "shieldedentity", "mob")) and (
            "health" in m or "die" in m or "kill" in m or "hurt" in m or "death" in m):
        return "血量/死亡"
    if any(k in t for k in ("entitylookup", "entitysection", "classinstancemultimap", "entityticklist", "persistententitysectionmanager")):
        return "索引/追踪"
    if "player" in t:
        return "玩家侧"
    if any(k in t for k in ("level", "serverlevel", "chunkmap", "entitymanager")):
        return "世界/实体管理"
    return "其它"


def main(out_path):
    rows = []
    seen = set()
    for root in ROOTS:
        if not os.path.isdir(root):
            continue
        for dirpath, _, files in os.walk(root):
            for fn in files:
                if not fn.endswith(".java"):
                    continue
                p = os.path.join(dirpath, fn)
                rel = p.replace("\\", "/")
                if rel in seen:
                    continue
                seen.add(rel)
                try:
                    text = open(p, encoding="utf-8", errors="replace").read()
                except OSError:
                    continue
                if "@Mixin" not in text and "@Accessor" not in text:
                    continue
                targets = []
                for blk in annotation_block(text, "@Mixin"):
                    targets += re.findall(r"([A-Za-z0-9_$.]+)\.class", blk)
                targets = sorted(set(t.replace("net.minecraft.", "") for t in targets))
                inj = []
                for tag in INJECT:
                    for blk in annotation_block(text, tag):
                        vals = strings(blk)
                        if vals:
                            inj.append((tag, vals))
                        else:
                            inj.append((tag, []))
                keys = sorted({k for k in KEYS if k in text})
                if not targets and not inj:
                    continue
                rows.append({
                    "file": os.path.basename(p),
                    "targets": targets,
                    "inj": inj,
                    "keys": keys[:5],
                    "cat": classify(targets, [v for _, vs in inj for v in vs], text),
                })

    rows.sort(key=lambda r: (r["cat"], r["file"]))
    cnt = Counter(r["cat"] for r in rows)
    lines = ["# toaru 注入面自动清单（脚本生成，勿手改）", "",
             f"源文件数: {len(rows)}；分类计数: " + "、".join(f"{k}={v}" for k, v in cnt.most_common()), "",
             "| # | 类 | @Mixin 目标 | 注入注解 → method/target | 关键调用 | 分类 |",
             "|---|---|---|---|---|---|"]
    for i, r in enumerate(rows, 1):
        inj = "<br>".join(f"{tag}: " + (", ".join(f"`{v}`" for v in vs) if vs else "—") for tag, vs in r["inj"])
        lines.append("| {} | `{}` | {} | {} | {} | {} |".format(
            i, r["file"], ", ".join(f"`{t}`" for t in r["targets"]) or "—",
            inj or "—", ", ".join(r["keys"]) or "—", r["cat"]))
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    open(out_path, "w", encoding="utf-8").write("\n".join(lines) + "\n")
    print(f"rows={len(rows)} -> {out_path}")
    print("categories:", dict(cnt))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "docs/TOARU-SURFACE-AUTO.md")
