# Tick 审计：每 tick 都在跑的东西（2026-12-09）

> 目的：在做"大事"之前，先看清 mod 里**每一 tick**都要执行哪些工作、哪些是浪费。
> 数据来自源码（`@SubscribeEvent` + `TickEvent` / mixin `tick` 注入），不含第三方 mod。

## 1. 服务端：每 tick 无间隔的处理器

| 处理器 | 频率 | 早退条件 | 每 tick 实际做了什么 |
|---|---|---|---|
| `Watchdog.onServerTick` | **每 tick**（`hard_lock_interval` 默认 1） | `mode != ENFORCE` 才退 | 对每只活着的傀儡 `check()`：多次反射读字段（`f_146795_`、`f_146801_`、位置）、索引查询、UUID map 操作、`noteGuardAnswer` 探针 |
| `DataGuard.onServerTick` | **每 tick** | `enabled=false` / 非 ENFORCE | 对每只傀儡把账本值写回 `DATA_HEALTH`（反射写） |
| `MotionGuard.onServerTick` | **每 tick** | `ENABLED=false` | `Anchor.liveSnapshot()`（复制一份活体列表）+ 每只傀儡的位移检查 |
| `ProtectRosterPublisher.onServerTick` | **每 tick** | 无 | 调 `AgentBridge.heartbeat()` = **`Class.forName` + `getMethod` + `invoke` 三次反射**；真正的名单推送每 40 tick |
| `Sanctuary.onServerTickForRetransform` | **每 tick** | 无 | `AgentBootstrap.drainDeferredRetransform()`（队列空时也很便宜，但仍是每 tick 一次调用） |
| `Projection.onServerTick` | **每 tick** | 非 ENFORCE 才退 | `mode != SEALED` 时只做常数比较；SEALED 时对全表解封 |
| `HealthLedger.onServerTickHot` | **每 tick** | `HOT` 空即退 | 只处理"最近被篡改"的傀儡（正常情况下是空表，成本≈一次 `isEmpty`） |
| `LivingEntityTickFreezeMixin`（mixin） | **每个 LivingEntity 每 tick** | 无 | `Projection.tickFrozen(this)`：判断"这只实体是否被封印" |

## 2. 服务端：有间隔的处理器

| 处理器 | 间隔 | 说明 |
|---|---|---|
| `Anchor.onServerTick` | 10 tick | 快照/重建 |
| `SanctuaryMaintain.onServerTick` | 5 tick | 维护 |
| `FlagGuard.onServerTick` | ~4–5 tick | 标志位守卫（避每 tick 反射） |
| `HealthLedger.onServerTick` | `AUDIT_INTERVAL` | 账本审计 |
| `GuardCanary.onServerTick` | 600 tick | 金丝雀 |
| `DiskShield.onServerTick` | 600 tick | 存档镜像 |
| `SavedDataGuard.onServerTick` | `INTERVAL` | **现在默认关闭**（`saveddata_scrub=false`） |
| `DamageReductionProbe.onServerTick` | 配置 | 探针，默认关 |

## 3. 客户端：每 tick

| 处理器 | 说明 |
|---|---|
| `ShaderEffects.onClientTick` | 每 tick 计数，20 tick 刷一次 |
| `RefractionFx.onClientTick` | 每 tick（`mode==null` 时早退） |
| `ImpactShockwaveFx.onClientTick` | 每 tick（无波时清空并早退） |
| `ComboTestTrigger.onClientTick` | 每 tick（`ENABLED` 门控） |

## 4. 明显的浪费（按收益排序）

1. **`AgentBridge.heartbeat()` 每 tick 反射三次**（`Class.forName` + `getMethod` + `invoke`）。
   缓存 `Method` 一次即可；或者把心跳降到每 20 tick（StallWatch 的判定是 10 秒）。
2. **`Watchdog` 每 tick 对每只傀儡反射读字段**。`hard_lock_interval` 默认 1，改成 2 立刻减半；
   字段可缓存为 `MethodHandle`/`Unsafe` offset（现在每次 `Field.get`）。
3. **`MotionGuard` 每 tick 复制 `Anchor.liveSnapshot()`**。`LIVE.isEmpty()` 时直接返回，
   或者把间隔设成 2。
4. **`LivingEntityTickFreezeMixin` 对所有 LivingEntity 每 tick 调 `Projection.tickFrozen`**。
   加一个 `volatile int frozenCount`：为 0 时直接返回，避免每个实体每 tick 的 UUID 查询。
5. **`DataGuard` 每 tick 写血**。只在 `raw != expected` 时写（若已如此则忽略）。

## 5. 怎么量化

- 原版：`/forge tps` 看整体；
- 我们的：`/ga guard diag`（`health=`、`projection=`、`motionguard=` 的计数）；
- 需要精确定位时，给上面几个处理器各加一对 `System.nanoTime()` 采样（每 200 tick 汇总一行），
  再开 `hurt_trace` 之外的 `tick_trace` 开关——不建议常开。

## 6. 备注

- 这些处理器**大多有早退**（模式/开关/空表），在"没有受保护傀儡"的普通世界里成本很低；
  真正贵的是"有傀儡 + ENFORCE"时的 `Watchdog` / `DataGuard` / `MotionGuard` 三件套。
- 客户端四个处理器都是**画面相关**，不影响服务端 tick。
