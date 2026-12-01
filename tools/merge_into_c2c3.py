# -*- coding: utf-8 -*-
"""把本会话的改动合并进"线上那套"（c2c3-forceregister）构建产物。

做法不是重编译，而是 **jar 级合并**：
  base   = mods-backup 里最新的 c2c3-forceregister（含 WorldIndexGuard / DataWriteGuard /
           ProtectedEntityPolicy / 客户端守卫等 src 里没有的类）
  overlay= 本地 `gradlew build` 的产物（含本会话新增的 FlagGuard / MotionGuard / SavedDataGuard /
           NbtScrub / Diag / EntityAllyMixin 与更新过的 Sanctuary / DataGuard / AgentBootstrap 等）
特殊处理：
  - `golems_arsenal.mixins.json`：两边 mixin 列表取并集
  - `golems_arsenal.refmap.json`：两边 mappings 取并集
  - `META-INF/MANIFEST.MF`：保留 base 的（Agent-Class / MixinConfigs 原样）
"""
import json
import sys
import zipfile

BASE = r"D:\我自己的包\.minecraft\versions\1.20.1-Forge_47.4.20\mods-backup\golems_arsenal-c2c3-forceregister.jar.bak-20261130-200007"
OVER = r"D:\编程文件\Asillycat's mod\1.20.1\golems_arsenal\build\libs\golems_arsenal-0.3.jar"
OUT = r"D:\编程文件\Asillycat's mod\1.20.1\golems_arsenal\build\libs\golems_arsenal-c2c3-merge-20261201.jar"

MIXIN_JSON = "golems_arsenal.mixins.json"
REFMAP_JSON = "golems_arsenal.refmap.json"


def load(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: z.read(i.filename) for i in z.infolist() if not i.is_dir()}


def union_mixins(a, b):
    da, db = json.loads(a), json.loads(b)
    out = dict(da)
    for key in ("mixins", "client", "server"):
        merged = list(dict.fromkeys(list(da.get(key, [])) + list(db.get(key, []))))
        if merged:
            out[key] = merged
    return json.dumps(out, indent=2, ensure_ascii=False).encode("utf-8")


def union_refmap(a, b):
    da, db = json.loads(a), json.loads(b)
    out = dict(da)
    m = dict(da.get("mappings", {}))
    for cls, entries in db.get("mappings", {}).items():
        m.setdefault(cls, {}).update(entries)
    out["mappings"] = m
    return json.dumps(out, indent=2, ensure_ascii=False).encode("utf-8")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    base, over = load(BASE), load(OVER)
    merged = dict(base)
    added = replaced = 0
    for name, data in over.items():
        if name == "META-INF/MANIFEST.MF":
            continue                      # 保留 base 的
        if name in merged:
            replaced += 1
        else:
            added += 1
        merged[name] = data
    merged[MIXIN_JSON] = union_mixins(base[MIXIN_JSON], over[MIXIN_JSON])
    merged[REFMAP_JSON] = union_refmap(base[REFMAP_JSON], over[REFMAP_JSON])

    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in merged.items():
            z.writestr(name, data)

    print(f"base entries={len(base)} overlay entries={len(over)} merged={len(merged)}")
    print(f"replaced={replaced} added={added}")
    for marker, label in [
        ("a_silly_cat/golems_arsenal/guard/index/WorldIndexGuard.class", "base: WorldIndexGuard"),
        ("a_silly_cat/golems_arsenal/guard/field/BlindFieldShadow.class", "base: BlindFieldShadow"),
        ("a_silly_cat/golems_arsenal/guard/ProtectedEntityPolicy.class", "base: ProtectedEntityPolicy"),
        ("a_silly_cat/golems_arsenal/guard/sanctuary/FlagGuard.class", "ours: FlagGuard"),
        ("a_silly_cat/golems_arsenal/guard/sanctuary/MotionGuard.class", "ours: MotionGuard"),
        ("a_silly_cat/golems_arsenal/guard/sanctuary/SavedDataGuard.class", "ours: SavedDataGuard"),
        ("a_silly_cat/golems_arsenal/guard/sanctuary/Diag.class", "ours: Diag"),
        ("a_silly_cat/golems_arsenal/mixin/EntityAllyMixin.class", "ours: EntityAllyMixin"),
    ]:
        print(f"  {label:28s} {'YES' if marker in merged else 'NO'}")
    mj = json.loads(merged[MIXIN_JSON])
    print("mixins total =", len(mj.get("mixins", [])) + len(mj.get("client", [])))
    print("agent bytes =", len(merged.get("sanctuary-agent.jar", b"")))
    print("out =", OUT)


if __name__ == "__main__":
    main()
