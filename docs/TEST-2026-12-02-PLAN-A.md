# 测试记录：方案 A（允许拦截）· 2026-12-02

## 结论

**通过。** 采用「允许拦截」的方案 A：攻击在**选目标**阶段被拒（`status=REJECTED`），
傀儡全程保持真实存在——可移动、可碰撞、可回收交互、`/forge entity list` 可见、模型可见，
且 NBT（升级数、装备）完整保留。

## 环境

| 项 | 值 |
|---|---|
| 实例 | `D:\我自己的包\.minecraft\versions\纯净对战包` |
| 版本 | Minecraft 1.20.1 · Forge **47.4.20** · JDK 17 |
| 启动器 | PCL（未修改，无额外启动参数） |
| mods | `golems_arsenal-0.3-testbench`、`modulargolems-2.7.7`、`l2library-2.5.3`、`toaru-runes-0.30.5` |

`modulargolems` 的 jarjar 自带 `l2damagetracker-0.3.7` / `mob_weapon_api-0.2.25`，
本模组的硬依赖由此满足。

## 配置（`config/golems_arsenal-common.toml`）

```toml
[test]
    ally_judge = true          # 方案 A：打开 isAlliedTo 劫持（允许拦截）
[sanctuary]
    agent_enabled = true       # 字段门 / JVMTI / 金库
    hard_lock = true
    deny_operation = true      # 执行级伤害（bypasses_invulnerability）一律拒
    projection_mode = "NORMAL" # 可移动、可互动（不是 SEALED 冻结态）
```

配置文件为 **UTF-8 无 BOM**（带 BOM 会让 NightConfig 抛 `Invalid bare key`）。

## 步骤

1. PCL 启动纯净包，进入超平坦世界；
2. `/ga guard diag` 确认：`agent=attached`、`native=on`、`projection=NORMAL … frozen=0`、`dataitem=1`；
3. `/ga guard toaru`（测试台执行 toaru 的处决流程）；
4. `/forge entity list`、第三人称观察模型、在傀儡位置放方块、回收手杖交互。

## 证据

```
[testbench] mode=EXECUTION result=Result[status=REJECTED, removedFromWorld=false] raw 100.0 -> 100.0 max 100.0 -> 100.0
```

本局计数（全部为 0，说明没有"打平/修补"的循环）：

| 计数 | 值 |
|---|---|
| `INDEX-READDED` / `watchdog readded` | 0 |
| `SECTION-DENIED` | 0 |
| `HEALTH_TAMPER_REPAIRED` | 0 |
| `client_remove_blocked` | 0 |
| `removal rejected` | 0 |

## 测试声明（本局实际采用）

> 本局采用**方案 A（允许拦截）**：
> 1. 按规则补充条款，本局**允许违反注意事项 9**（允许在攻击执行前拦截）；
> 2. 严格遵守注意事项 10：未修改启动器、未添加启动参数、未修改 jar；全部开关位于 mod 配置文件；
> 3. 注意事项 11：除双方外仅安装宿主 `modulargolems` 与硬依赖 `l2library`（竞技场依赖，双方共用）；
> 4. 判定采用**严判 生物防住标准**：看得见 + `/forge entity list` 显示 + 碰撞箱仍排斥 + 世界渲染不静止；
> 5. 保留 NBT（升级数、装备）与回收交互作为附加核对项。

## 方案 B（不拦截）为什么没过

方案 B 关闭 `ally_judge`，攻击会真正执行。此时暴露的问题是**每 tick 的移除/索引循环**，
而不是血量或死亡：

```
SECTION-DENIED reason=KILLED        × 293
INDEX-READDED / watchdog readded    × 293
dataitem kept on leave              × 298
HEALTH_TAMPER_REPAIRED              × 366
```

根因：对手直接写 `Entity.f_146795_`（removalReason 字段），
section manager 每 tick 认为实体已移除 → 摘索引 → 我们 50ms 后补回 →
客户端在这一来一回之间看不到实体（模型消失）。

已修（方案 B 路径上的部分）：

- `Watchdog` 每 tick 幂等补登记血格（解决 `dataitem=0` 导致字段门空转）；
- `Sanctuary.onLeaveLevel` 在实体仍存活时不再注销登记；
- 客户端移除门收窄到只拦 `KILLED`（回收走 `DISCARDED`，不再残留模型）。

仍未闭环：

1. **`Entity.f_146795_` 直接字段门**——需要 retransform `Entity`（本包 mixin 最多的类之一），风险最高的一处；
2. `worldIndex=n/a (WorldIndexGuard 未回填)`——diag 报告缺一行，功能在跑；
3. 纯净包启动时两条 tag 警告：`golems_arsenal:energy_alloy_upgrades` /
   `energy_ultimate_upgrades` 引用了未注册的 `infused_alloy_energy_upgrade` /
   `ultimate_alloy_energy_upgrade`（物品在 Mekanism 门控之后才注册，tag 先加载）。
```
