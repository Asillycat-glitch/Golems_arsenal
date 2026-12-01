# 防御清点 + toaru 通读（2026-12-01）

> 读法依据：`docs/READING-GUIDE.md`。
> 防御代码在 **`golems_arsenal-generic`（`defense/generic-t1`）**；agent/native 源码在
> **`golems_arsenal`（`experiment/background-refraction`）**；toaru 反编译在 `_toaru_full/`（243 类 / 76 mixin）。
>
> 本文分三块：**A 我们有什么**（按层，标"真/半/死"）、**B toaru 怎么做**（逐链，带行号）、
> **C 覆盖矩阵 + 本轮更正的三条旧结论**。

---

# A. 我们的防御，按层清点

## A0. "受保护"其实有五套口径（先记住，否则会互相打架）

| 口径 | 定义 | 调用者 |
|---|---|---|
| `ProtectedEntityPolicy.protects` | 非客户端 + `AbstractGolemEntity` + `ownerUUID != null` + 非正常生命周期（`guard/ProtectedEntityPolicy.java`） | 门层统一判据 |
| `Anchor.isProtectedUuid / isProtectedForContainer` | 服务端活体快照里的 UUID / DataItem 归属 | 移除、数据写、客户端包 |
| `HealthLedger.owned/track` | `owner != null` + `ServerLevel` | 账本与修复 |
| `IndexGuard.protectedAlive` | 上一行 + `mode()==ENFORCE` + 非死亡窗口 | 索引/tick/直伤 |
| `DamageAdmission.isProtected` | 开关 + 类型 + 非客户端 + (`owned_only` ? 有主 : true) | 写入口 mixin |

> "活着"的唯一权威是账本 `expected > 1.0`；raw / `getMaxHealth` / `isDeadOrDying` 一律视为不可信。

## A1. 判据与状态机（mod 层）

| 组件 | 作用 | 现状 |
|---|---|---|
| `guard/sanctuary/Sanctuary.java` | 伤害裁决（`LivingAttackEvent` HIGHEST）+ 死亡否决（`LivingDeathEvent`） | 真 |
| `SanctuaryRules` / `SourceKind` | 伤害来源分类（OPERATION / UNATTRIBUTED / …） | 真 |
| `SanctuaryScopes` | 线程级作用域（`inLoad/inDeath/inInternal/isAdmitted`），全部是**放行口** | 真（也是最容易被滥用的口） |
| `SanctuaryMode` | `OFF / SHADOW / ENFORCE` | 真 |
| `WindowGuard` / `CombatAdmission` | hurt 窗口与战斗准入 | 真 |

## A2. 写入口（三条线，覆盖面完全不同）

| 线 | 组件 | 覆盖 | 备注 |
|---|---|---|---|
| mod mixin | `DataWriteGuard` + `SynchedDataGuardMixin`（generic） | `SynchedEntityData#set` / `assignValue` | 只认血量 accessor + 受保护；`DENIED` 计数在 `DataWriteGuard.statusLine` |
| mod mixin | `HealthDataItemSealMixin`（experiment）/ `DamageAdmission` 的 DataItem 封条 | `DataItem#setValue` | **拦不住直写字段**（toaru 就是直写） |
| mod mixin | `CompoundTagUuidGuardMixin` | `CompoundTag.putUUID` | 拦不住 `int[4]` 编码（toaru 的账本正是这么写的） |
| agent 字节码 | `SanctuaryTransformer.FieldWriteVisitor` + `GuardRuntime.nativeFieldWrite` | **只对"外来 mod 类"自己的 PUTFIELD / 调用点** | 原版类里的写看不见 |
| agent 方法体 | `BODY_REPLACE`（`LivingEntity#getHealth/setHealth/...`） | 原版方法体替换 | 被宿主 `GuardedEntity` 的 final 覆写绕过 |
| native 表 | `sanctuary-win-x86_64.arcane`：JNI `Set*Field` + `jvmtiEnv` `Redefine/Retransform/AddCapabilities` | 任何线程的 JNI 表写 / 任何 JVMTI 表调用 | **2026-12-01 之前 JVMTI 门恒未安装**，已修（见 `NATIVE-JVMHOOK-2026-12-01.md`） |

## A3. 血量权威与同步

| 组件 | 作用 | 现状 |
|---|---|---|
| `guard/HealthLedger.java` | 每实体 `expected`；`LivingDamageEvent` LOWEST 记账 + 每 tick 审计 | 真（会"只采纳向上"，未准入伤害不记账） |
| `guard/HealthLedgerData.java` | SavedData `golems_arsenal_health_ledger`，重启后继续对账 | 真 |
| `HealthAuditMath` | 审计算术 | 真 |
| `guard/sanctuary/RawHealthSync.java` | 每 tick 把 raw 顶回 `guardedData`（宿主自己的写法） | 半：修的是服务端 raw，**下发**靠脏标记 |
| `guard/sanctuary/DataGuard.java` | 每 tick 收敛（血量/位置/entity data）；批量熔断阈值 | 真（默认只统计，回写按配置） |
| `guard/SoulRegistry` + `SoulAuthority` + `GolemSoul` + `SealedFloat` | 灵魂身份 + 离线 authority 快照（不持 Entity） | 真（authority 线程只审计/持久化） |

## A4. 存在性（移除 / 索引 / 跟踪 / 重建）

| 组件 | 作用 | 现状 |
|---|---|---|
| `RemovalGuard` | 按 `RemovalReason` 判，`KILLED/DISCARDED` 默认拦（留回收窗口） | 真 |
| `IndexGuard` | `ClassInstanceMultiMap/EntityLookup/EntityTickList/EntitySection` 摘除门 + `reindex` | 真 |
| `guard/index/WorldIndexGuard.java` | 按**类型**找容器、补 `add`、清 stale id、客户端 `installClient` | 真（54KB→69KB，generic 版） |
| `TrackKeeper` | 玩家 tracking 修补（服务端有、客户端看不到时重发） | 真 |
| `Anchor` | 活体快照 / 重建 / `liveSnapshot()` / 客户端 id 判定 | 真（`statusLine` 无调用者） |
| `BlindFieldShadow` | 每 tick 复位 4 个原版字段（`isAddedToWorld/dead/deathTime/removalReason`） | 真（只管原版字段，管不到混入字段） |
| `GuardCanary` | 守卫类"完整性"探针 | 半（`statusLine` 无调用者） |
| `VisibilityGuard` / `GhostTargetGuard` | 可见性/AABB、清敌对 AI 的旧 target | 真 |
| `ResurrectFromVault` / `DeathTerminal` | 金库复活 / 一次性终态 + 可接受死亡视图 | 部分（`resurrect` 旧路径无调用者） |

## A5. 身份与灵魂

- `IdentityGuard`：移除被拦时轮换 UUID（`setUUID`），并迁移账本/客户端键；
- `SoulRegistry`：`SOULS / PROJECTIONS / TOKENS`，NBT 里只存随机 token；
- 已知缺口：**UUID 轮换不通知客户端**（客户端只在 spawn 包见过旧值）。

## A6. 客户端（generic 独有，43+4 个 mixin 注册）

| 组件 | 作用 |
|---|---|
| `ProtectedEntityPolicy` | 客户端/服务端统一"受保护"谓词 + `runRebuild` 放行 |
| `ClientAuthorityEvents` | 每 2 tick 用权威血量覆盖本地 `DataItem`（单机/局域网有效） |
| `ClientIndexEvents` / `ClientProjectionSync` / `ClientProjectionWatch` | 客户端实体容器换门、重发 add/data/teleport |
| `ClientLevelRemoveGuardMixin` / `ClientboundRemoveEntitiesPacketGuardMixin` / `ClientboundSetEntityDataGuardMixin` / `ClientboundEntityEventGuardMixin` / `ClientCustomPayloadGuardMixin` | 拦"移除/血量/事件/自定义 payload" |
| 自有协议 `ClientboundProtectEntityPacket` / `ClientboundAllowRemovalPacket` | 客户端权威副本 |

> 判据仍以 **int id** 为主；toaru 的 `setId` 注入能打穿（见 B5）。

## A7. 自保护

| 层 | 组件 | 现状 |
|---|---|---|
| agent | `SelfGuard`（pin + 还原）、`TransformerPriority`（抢链头）、`Quarantine`（外来帧标记）、`Scrubber`（墓碑清扫） | pin 已接线（`AgentBootstrap.java:172` 反射 `armSelfPin`）；`Quarantine` 仍把 `a_silly_cat.golems_arsenal.` 整包当中立；`Scrubber` 只扫 static Map/Collection |
| native | `sanctuary_jvmhook.c`（JNI/JVMTI 表门）、`sanctuary_vault.c`（双副本 + VEH 计数） | 表门 2026-12-01 起真正安装；金库只记录不阻止 |
| 进程外 | `supervisor/AuthorityServer` | 设计稿：无人启动、无人连接 |
| 磁盘 | `DiskShield`（size+mtime+SHA1 清单） | 辅助；`lockJars()` 默认不启用 |

## A8. 观测与测试

- `/ga guard diag`（generic：内联；experiment：`guard/sanctuary/Diag.java`）——本轮把 `native=n/a` 换成真实状态 + `jvmtiDenied`；
- `/ga guard dump`（`guard/Dump.java`）——三数据面逐行快照，dump → 打 → dump 做 diff；
- `/ga guard watch|identity|removal|sanctuary|projection`；
- `Selftest`（9 个样本）/ `TechScan`（按能力签名扫 jar）/ `GuardCanary`（死诊断）；
- 测试台在 `golems_arsenal-testbench`（`testbench` 分支，默认不进构建）。

## A9. 一页矩阵

| 层 | 能不能"看见"对手的写 | 能不能"阻止" | 备注 |
|---|---|---|---|
| mod mixin（方法/事件） | 只有走这些方法/事件的 | 能（受保护时） | 对手把写搬进原版类就失效 |
| agent 字节码 | 只有外来 mod 类自己的写 | 能（同上） | 原版类不覆盖 |
| native JNI 表 | 所有 JNI 表写 | 能（本轮起） | 不覆盖 PUTFIELD/Unsafe |
| native JVMTI 表 | redefine/retransform/addCapabilities | 能（本轮起，待实测） | 不覆盖 AV 自持指针的通道 |
| 每 tick 收敛 | 不"看见"，只对齐 | 能拉回，**下发有限** | 成本恒定，兜底用 |

---

# B. toaru 通读（243 类 / 76 mixin / 79 个 mixin 源码）

## B0. 规模与证据

- jar：`toaru-runes-0.30.5-1.20.1.jar`（49.8 MB），`dev/othinus/toaru/mixin/*` **76 个**；
- 反编译：`_toaru_full`（243 类，含 ascension 32 / client 37 / network 19 / 根包 79）；
- 注入面清单：`docs/TOARU-SURFACE-AUTO.md`（脚本 `tools/toaru_surface.py` 可重跑）。

## B1. 它的权威状态是 5 层

| 层 | 载体 | 我们碰过吗 |
|---|---|---|
| L0 | `Entity.f_19820_`（UUID） | ✅ `IdentityGuard` |
| L1 | 混入字段 `toaru$terminated / toaru$erased / toaru$erasedInstance / toaru$maximumAnchor / toaru$birthOrigin`（`GungnirLivingEntityMixin:40-49`、`GungnirEntityMixin:40-63`） | ⚠️ 只能"每 tick 复位"，且要按字段名模式 |
| L2 | `persistentData`：`toaru_birth_origin_v1`、`CustomBossIdentity`、`toaru_guarded_maximum_v1`（`GungnirLineage:16,23-44`） | ⚠️ 只有 `CompoundTagUuidGuardMixin`（按方法名拦，`int[4]` 绕过） |
| L3 | SavedData `toaru_gungnir_erasures`：`erased:Set<UUID>`（`int[4]` 编码）+ `origins`（`GungnirLedger:112-144`） | ⚠️ 没有"语义扫描 + 清理"的存档门 |
| L4 | 网络：`toaru:gungnir_death`（`entityId, uuid, removed`）、`gungnir_guard`（`active, floor`） | ⚠️ 只有 3 个客户端守卫，判据是 int id |

## B2. 目标判定链（**最值得打的一环**）

```
executeInternal / eraseInternal
  ├─ GungnirProtection.active(target)          → 对我们恒 false（它只保护"玩家 + 有枪/被庇护"）
  └─ TerminalAuthority.mayTarget(caster, target)
        = ritualTarget(...) || CombatMagic.canTarget(caster, target)
        CombatMagic.canTarget:
          target != caster && !target.isSpectator() && !target.isAlliedTo(caster)
          && !(target 的 owner == caster)
```

代码：`GungnirExecution.java:75-80`、`TerminalAuthority.java:66-68`、`CombatMagic.java:130-144`。

→ **`isAlliedTo(caster)==true` 就能让整条链在第一段 `return false`**（不记录、不移除、不发视觉包）。
这就是 R9（`EntityAllyMixin` / `GuardedEntityAllyMixin`）为什么是收益最高的一条：它不需要赢任何竞速。

## B3. 执行链逐行（**这里更正了旧文档的理解**）

`GungnirExecution.executeInternal`（`:75-153`）：

```java
if (GungnirProtection.active(target)) return false;              // 我们不可达
if (caster.level()!=target.level() || !mayTarget(...)) return false; // ← R9 打这里
else if (!(target instanceof Player) && target.isRemoved() && !indexed(target)) {
    finishCollateralRemoval(target); return false;                // 只发视觉包
}
boolean retainedBody = !(target instanceof Player) && indexed(target);
if (!retainedBody && !GungnirLedger.shouldBlock(target)) {
    if (!target.isAlive()) return false;                          // ← 只有"没被记录 + 已经死了"才早退
}
if (casterDuringStrike(target) != null) return false;             // 重入窗口
if (state.toaru$isTerminated()) { if (indexed) removeNonPlayer(target); ... }
else if (target.isRemoved() && !indexed(target)) return false;
else performExecution(...)                                        // 真终止：封印上限 → hurt(MAX_VALUE) → 清零 → die → 移除
```

**关键更正**：`shouldBlock`（6 条判据）**并不阻止一次抹除**——

- 它成立时只是"跳过 `isAlive()` 早退"，继续往下执行；
- 它不成立且目标活着时，同样继续执行；
- 所以 **清账本（R1/R2/R3）的价值在于"拆掉它的记录/每 tick 复写/批量重放"，不在于"阻止这一次移除"**。
  阻止这次移除只有两条：`mayTarget`（R9）与 `GungnirProtection.active`（不可达）。

`performExecution`（`:155-241`）真正做的事：`setNoAi(false)` → `noPhysics?` → `setHealth(0)` →
`beginTermination(caster)` → `hurt(DAMAGE_TYPE, MAX_VALUE)` → `die(source)` → `removeNonPlayer`。
`removeNonPlayer`（`:243-257`）会 `pinOriginalIdentity`（把 UUID/id 写进账本）+ `settleAndRemoveNonPlayer`（掉落/血条/Omni 清理 + `finishRemoval`）。

## B4. 每 tick 复写与直写

- `GungnirLivingEntityMixin.tick` HEAD（`:234-246`）：`isTerminated()` → `forceZeroHealth()`；
- `forceZeroHealth`（`:136-140`）→ `((GungnirHealthStorage)entity.getEntityData()).toaru$writeHealth(f_20961_, 0)`；
- `GungnirSynchedDataMixin.toaru$writeHealth`（`:44-54`）→ 取 `DataItem` → 强转 `GungnirHealthCell` → `toaru$writeHealthValue(0)`；
- `GungnirHealthCellMixin.toaru$writeHealthValue`（`:59-73`）**直接写 `f_135391_`**，不经过 `setValue`；
  同文件 `:75-88` 还在 `setValue` 上用 `@ModifyVariable` 强行把入参改成 0。

→ 结论没变但更精确：**方法门（`setValue`/`set`/`assignValue`）对它无效；能对上的只有"字段级"或"读侧 + 客户端"**。

## B5. 容器 / 索引 / tick 接管

| 手法 | 代码 | 后果 |
|---|---|---|
| `@Accessor entityManager/entityTickList/players` + `@Invoker addEntity` | `GungnirServerLevelAccess.java` | 直接拿容器，绕开所有方法门 |
| `PersistentEntitySectionManager.addEntityWithoutEvent` HEAD 拒绝 | `GungnirEntityManagerMixin.java:204-220` | 被记录过的实体**进不了世界** |
| `EntityLookup` / `EntityTickList` 直取删除 | `GungnirLookupMixin` / `GungnirTickIndexMixin` | `INDEX-DENIED` 之后仍可能被摘 |
| `ServerLevel.tickNonPassenger/tickPassenger` HEAD | `GungnirServerLevelMixin.java:30-63` | 跳过被记录实体的 tick |
| `@Redirect Entity.tick / rideTick` | `GungnirBossContextMixin.java` | tick 调度被接管（可跳过/重复） |
| `Entity#setId / setUUID / setLevel / setPose / unsetRemoved` HEAD | `GungnirEntityMixin.java:265-340` | 改客户端 int id → **打穿我们所有按 id 的客户端判据**；`unsetRemoved` 让实体"复活" |

## B6. 客户端呈现（**模型消失的第二、第三条通道**）

- `GungnirDeathPayload.confirmRemoval`（`:45-51`）：向该维度**所有玩家**发 `toaru:gungnir_death`，`removed=true`；
- 客户端 `GungnirDeathVisuals.receive`（`:53-99`）：把 UUID 记进 `CONFIRMED`，下一 tick 对"UUID 命中"的实体调
  `forceClientRemoval → level.removeEntity(...)`；
- `GungnirClientLevelMixin`：`removeEntity` 会被它自己**延迟**（为了播死亡动画），`addEntity` 会拒绝"已确认"的 UUID。

→ 我们只拦原版包不够：**必须按语义丢 `toaru:gungnir_death` 里 `removed=true` 且命中受保护 UUID 的包**，
且客户端判据要 `(id, uuid)` 双键（它 `setId` 一改，单 id 就失效）。

## B7. 控制类与批量（M7 / M8）

- `ascension/FairyNegation.java`：`WeakHashMap<Server, Map<UUID,Mark>>`，每 tick 把 `deltaMovement` 归零 +
  `navigation.stop()` + 压制治疗上限（`:68-90`）；只排除"它自己保护的对象" → 傀儡可被直接标；
- `ascension/TreeExtinction.java`：`clearLife` 遍历**整个维度**的 `LivingEntity`（`:54-73`），
  逐只 `service().erase(caster, t)`（`:75-100`），失败进 `PENDING`（`IdentityHashMap` 支撑）每 tick 128 只重放；
  豁免只有 `ArmorStand`、`toaru_ephemeral_ritual` 标签、`GungnirProtection.active`。

## B8. 隐藏容器（M9）

`WeakIdentitySet`（`WeakReference` + identity hash）、`TerminalAuthority.Key`（弱引用 Key + `ReferenceQueue`）、
`FairyNegation.MARKS`（`WeakHashMap<Server, Map<UUID,Mark>>`）、`TreeExtinction.PENDING`（`WeakHashMap<Server, Set<LivingEntity>>`）。
`Scrubber` 的判据是"static Map/Collection + 按 UUID 匹配" → 这四种**全部漏掉**。

## B9. 新发现（本轮才读到，旧文档没有）：它借用 ArcaneVortex 的 native agent 改写原版类

`GungnirArcaneRuntimeBridge.java`：

- `:45-47` 反射 `com.luoee.arcanevortex.NativeAgent.NativeAgentBridge#isInitialized`；
- `:215` `api.registerTransformer(IClassTransformer)` 注册自己的 transformer；
- `:226-229` `retransform(Class[])`，失败再 `nativeForceRetransformClasses(Class[])`；
- 目标类：`Entity / LivingEntity / Player / ServerPlayer / LocalPlayer`（`:19-25`）；
- `transform()`（`:272-331`）在 `getHealth/getMaxHealth/isAlive/isDeadOrDying/isRemoved/getRemovalReason`
  的**每个 return 前**插入 `GungnirArcaneRuntimeBridge.health/alive/dying/removed/reason` 包装（`:349-389`）。

意义：

1. 这是一条**完全绕过 ModLauncher / Mixin / 我们 agent transformer 的改写通道**（走 AV 的 native agent）；
2. 它做的正是"读侧伪装"——和我们 `GuardedEntityHealthReadMixin` 同类，但它在**原版类**上；
3. **本轮修好的 JVMTI 表门是否拦得住它，取决于 AV 的 retransform 是否走共享 `jvmtiInterface_1` 表**——
   若是，则它的 `nativeForceRetransformClasses` 会收到 `JVMTI_ERROR_NOT_AVAILABLE`，这是本轮最有价值的待实测点
   （观测：`/ga guard diag` 的 `jvmtiDenied` 是否增长）。

## B10. 它对"别人的守卫类"的通用手法

`GungnirOmni*` 五个 mixin 直接 mixin OmniMobs 的守卫类（`EntityRemovalUtil` / `GetHealthModifyUtil` /
`AccessChecker` / `MetapotentFlashfurLevel`），多个带 `priority = Integer.MAX_VALUE`、`remap = false`。
→ 对我们的 `DamageAdmission / DataWriteGuard / Anchor` 做同样的事只是时间问题；
`Quarantine` 把本模组整包当中立、`SelfGuard` 不含 `mixin/` 包，是两条已知缺口。

---

# C. 覆盖矩阵（向量 × 门 × 结论）

| 向量 | 我们看得见？ | 拦得住？ | 依据 |
|---|---|---|---|
| `hurt` / `LivingAttackEvent` | 是 | 是（ENFORCE） | `Sanctuary` |
| `setHealth` / `set(accessor)` / `assignValue` | 是 | 是（受保护时） | `DataWriteGuard`、`SynchedDataGuardMixin`、`HealthDataItemSealMixin` |
| 直写 `DataItem.f_135391_` | **否**（Java 层） | 否；靠每 tick 回写 + 客户端权威 | 本轮 native 表门只覆盖 JNI/表级，不覆盖同进程直写内存 |
| `remove/setRemoved/discard` | 是 | 是 | `RemovalGuard`（`removal rejected` 实测） |
| 容器直取（`@Accessor`） | 部分（`WorldIndexGuard` 反推） | 部分 | 只能"补回去"，不能阻止写 |
| tick 调度（`@Redirect Entity.tick`） | **否** | 否；只能靠 `tickCount` 自检 | 未实现自检 |
| `setId`（客户端 int id） | **否** | 否；会打穿按 id 的客户端门 | 需要 `(id,uuid)` 双键 |
| 自定义包 `toaru:gungnir_death` | 部分 | 未按语义拦 | `ClientCustomPayloadGuardMixin` 需核对 |
| 控制类（`FairyNegation`） | **否** | 否（只能每 tick 复位运动） | `MotionGuard` 类规则未落地到 generic |
| 批量抹除（`TreeExtinction`） | 逐只看得见 | 拦得住单只，无速率面 | 熔断规则未在 generic |
| 隐藏容器 | **否** | 否 | `Scrubber` 判据太窄 |
| 对我们守卫类 mixin | **否** | 否 | `Quarantine`/`SelfGuard` 覆盖不足 |
| AV native agent 改写原版类 | **待实测**（本轮表门可能拦到） | 待实测 | `GungnirArcaneRuntimeBridge` |

---

# C2. 本轮更正的三条旧结论

1. **"清账本/清 NBT 能阻止抹除"——不准确。**
   `shouldBlock` 从不 `return false`；它成立时反而跳过 `isAlive()` 早退。真正阻止抹除的是 `mayTarget`（R9）。
   清记录的价值是：停掉它每 tick 复写、停掉批量重放的判定、减少 `INCOMPLETE` 重试。

2. **"索引一致性是阻止移除的一环"——不准确。**
   `indexed(target)==true` 只是让 `retainedBody` 成立（跳过 `shouldBlock` 检查），执行照样往下走。
   `IndexGuard/WorldIndexGuard` 的价值是"我们还能找到并救回实体 / 客户端还能被 tracking"，不是"阻止这次移除"。

3. **"toaru 只有 mixin 一条改写通道"——不完整。**
   它还有 **AV `NativeAgentBridge` 注册 transformer + retransform** 的通道（B9），
   旧文档（`TOARU-ATTACK-SURFACE-2026-11-30.md` 七类）没有这一类。

---

# D. 下一步（按收益/成本排，不并行）

1. **实测本轮 native 表门**：`jvmtiDenied` 是否随 toaru 施法增长 → 决定 B9 是"已拦"还是"要另开门"。
2. **客户端按语义丢 `toaru:gungnir_death(removed=true)`**，判据改 `(id,uuid)` 双键（模型消失的主通道）。
3. **`Scrubber` 扩到弱引用/identity 容器**（M9 四种结构），否则它记录的标记永远清不掉。
4. **`Quarantine`/`SelfGuard` 覆盖 `guard/` 与 `mixin/` 包**（B10 的反制预备）。
5. 控制类与批量的门（`MotionGuard` / 批量熔断）从 experiment 线移植进 generic，并先按 §0.4 的冲突表核对。

> 本轮只做了第 1 项的前置：把 native 侧从"不可构建/不可测试/无 diag"变成
> `build.ps1 + test.ps1 + /ga guard diag`。见 `docs/NATIVE-JVMHOOK-2026-12-01.md`。

## D2. 2026-12-01 晚：第 2 项已落地（客户端权威名单）

toaru 的 `toaru:gungnir_death(removed=true)` 是在**客户端**直接调
`ClientLevel#removeEntity`，服务端门一个都不经过。现在补上：

| 件 | 作用 |
|---|---|
| `guard/client/ClientAuthority` | 客户端只读名单（UUID 集合）+ `blocked` 计数 |
| `network/ClientboundProtectRosterPacket`（id 6） | 服务端每 40 tick 全量推一次，登录时立即推 |
| `guard/client/ProtectRosterPublisher` | 名单来源 `Anchor.liveSnapshot()` 里有主、非客户端的傀儡 |
| `RemovalGuard.allow` 客户端分支 | 名单内 + `KILLED/DISCARDED` → 拒绝（`client_remove_blocked` 计 5 条） |
| `EntityIsRemovedGuardMixin` / `EntityOnRemovedGuardMixin` | 客户端读侧同步撒谎/取消 `onRemovedFromWorld` |

判据是"**服务端此刻还认为它活着**"（名单），不是"有主"——真死/回收/跨维度时名单里没有它，照常移除，不留幽灵。

> 已知边界：名单有 ~2 秒（40 tick）的滞后；真死时可能短暂幽灵。
> 下一项（D3）= 把守卫里的 `isRemoved()/getRemovalReason()/isDeadOrDying()` 换成 raw 字段/账本，
> 防止对手用 `@WrapMethod` 对我们撒谎。
