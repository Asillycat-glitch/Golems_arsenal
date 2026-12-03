# 存档安全：哪些代码会写进存档，卸载后怎么办（2026-12-03）

> 目的：这版防御有三处会**真正改动存档**。本文写清楚"改了什么、默认开还是关、卸载/回退时怎么体检"，
> 避免出现"某个 mod 加载一次之后卸载，存档就坏了"那类问题。

## 1. 会写存档的三处

| # | 代码 | 写的是什么 | 默认 | 卸载 mod 后 |
|---|---|---|---|---|
| 1 | `Projection.seal()` | 实体 NBT：`NoAI=true`、`Invulnerable=true`，以及 `GolemsArsenalProjectionSealed` / `…PriorNoAi` / `…PriorInvulnerable` | **NORMAL**（不再封印） | 进世界时 `Projection.repairLegacySeal()` 自动解封并写日志 `projection=UNSEALED-ON-LOAD`；**前提是 mod 还在**。完全卸载 mod 则需要手动清（见 §3） |
| 2 | `NbtScrub.scrub()` | 删除受保护傀儡 `persistentData` 里"看起来像 UUID"的键 | **关闭**（`sanctuary.nbt_scrub=false`） | 打开过就会永久删除其它 mod 存在傀儡上的 UUID 数据 |
| 3 | `SavedDataGuard.run()` | 遍历该维度**所有** `SavedData` 的 `Set/Map/List`，删掉受保护 UUID 并 `setDirty()` | **关闭**（`sanctuary.saveddata_scrub=false`），且跳过 `Anchor` / `HealthLedgerData` | 打开过可能删掉其它 mod 的世界数据 |

不会写存档的：`HealthLedgerData` / `Anchor` 自己的 `SavedData`（mod 不在时被忽略）、
`DiskShield` 的备份文件（残留文件，无功能影响）、配置文件、日志、agent 与 native 层（只改内存）。

## 2. 为什么之前很危险

- `projection_mode` 的**旧默认值是 SEALED**：封印会把 `NoAI` / `Invulnerable` 写进实体 NBT，
  而"封印前的原值"只存在内存。**重启一次就丢** → 再卸载 mod，傀儡永久冻结、永远无敌。
- `nbt_scrub` / `saveddata_scrub` 的旧默认是**开**：一次进世界就可能删掉别人的数据，而且 `setDirty()` 落盘。

三处现在都改成"默认安全"：

```toml
[sanctuary]
    projection_mode = "NORMAL"
    nbt_scrub = false
    saveddata_scrub = false
```

## 3. 卸载体检（把带过 mod 的存档拿去做玩具包时）

1. 先进一次**带 mod** 的实例（让 `repairLegacySeal` 有机会解封），确认日志出现：
   ```
   [Sanctuary] projection=UNSEALED-ON-LOAD uuid=…
   ```
2. 打开 `/ga guard diag`，确认：
   ```
   projection=projection=NORMAL(config) … frozen=0
   saveddata=saveddata{totalscrubbed=0 …}
   ```
3. 再进**不带 mod** 的实例，检查傀儡：
   - 能移动、能跟随、能被撞（不是 `NoAI`）；
   - 能正常受伤（不是 `Invulnerable`）；
   - 升级数、装备仍在（NBT 没被清）。
4. 如果第 3 步不通过，说明存档里还带着封印标记。手动清法：
   ```mcfunction
   # 1.20.1，先看 NoAI 标记
   /data get entity @e[type=modulargolems:metal_golem,limit=1] NoAI
   # 清掉（只对确实被封印过的那只做）
   /data remove entity @e[type=modulargolems:metal_golem,limit=1] NoAI
   /data remove entity @e[type=modulargolems:metal_golem,limit=1] Invulnerable
   /data remove entity @e[type=modulargolems:metal_golem,limit=1] GolemsArsenalProjectionSealed
   ```
   （`/data remove` 只删键，不动其它 NBT。）

## 4. 玩具包/主包的建议做法

- **不要在同一个存档上来回换 jar**：带防御的实例与玩具实例用**不同的世界**；
- 如果必须共用，先按 §3 体检一遍；
- 玩具包（无 agent 的 main 构建）**仍然带 mod 层**：上表第 1~3 条照样生效，
  所以 `projection_mode` 一定要是 `NORMAL`，两个 scrub 保持 `false`。

## 5. 相关提交

| 提交 | 内容 |
|---|---|
| `ae64f72` | `projection_mode` 默认 NORMAL；加载自愈；原值持久化；两个 scrub 改为 opt-in；`SavedDataGuard` 跳过自己的数据 |
