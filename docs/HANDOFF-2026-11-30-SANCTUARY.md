# Sanctuary 交接文档（2026-11-30）

> 这份文档的唯一标准是**代码和运行日志**。旧的 `docs/*.md` 只作为对照物，凡与本文冲突，一律以本文为准，
> 勘误表见 §9。文中所有结论都带 `文件:行号` 或日志证据；带「待验证」的条目是推断，不是结论。

---

## 0. 结论（2026-12-01 重修，按代码更正）

> **修订说明**：本文 11-30 版的三条结论有两条建立在"仓库里没有防御源码"这个错误前提上。
> 事实是**同一仓库有三个 worktree/分支**，我当时只在 `experiment/background-refraction`（本目录）里读。
> 下面三条是更正后的版本；§8 里"回填源码"的 P0 计划**作废**，按新的 §0.4 执行。

1. **源码没有丢，也不"落后于 jar"——它在另一个 worktree。**
   | worktree | 分支 | 内容 |
   |---|---|---|
   | `golems_arsenal`（本目录） | `experiment/background-refraction` | 武器/光影实验线，只带旧版防御子集（所以本文很多"死代码"结论只对本目录成立） |
   | **`golems_arsenal-generic`** | **`defense/generic-t1`（880d91d，ahead 3）** | **防御主线**：`WorldIndexGuard`、`DataWriteGuard`、`ProtectedEntityPolicy`、`BlindFieldShadow`、`SoulRegistry`/`SoulAuthority`/`GolemSoul`/`SealedFloat`、`SynchedDataGuardMixin`、`CompoundTagUuidGuardMixin`、`RawHealthSync`、`VisibilityGuard`、`SupervisorBridge`、`GhostTargetGuard`、`ToaruProbe`，**内联的 `/ga guard diag`**（`writeBypass{…}`/`rawSync{…}`），以及 `release/install-to-testpack.ps1`（产物/备份命名就是它生成的） |
   | `golems_arsenal-testbench` | `testbench` | 私有测试台 |
   部署 jar 与防御 worktree 的源码是对得上的；"回收源码"这件事已经由 `build/recover-1130` 完成，**但它是最后手段，不是第一步**。

2. **门控"看不见攻击"这个结论要分线看。**
   本目录（experiment）里 `VANILLA_GATES` 确实是空的、`guardDataItem/blockRemoval/…` 确实没有调用点；
   但防御线里已经有 `DataWriteGuard` + `SynchedDataGuardMixin`（`set`/`assignValue` 门）和
   `WorldIndexGuard`（索引/tick/section 自愈）。**不要拿本目录的"死代码"去描述线上防线。**

3. **"记录 INCOMPLETE 之后模型还是消失"仍然是客户端问题**（这条原结论只依赖 `DamageAdmission` 的
   `isClientSide()` 短路，未受影响）：客户端判据恒 false → 血量 0 → 死亡动画 → 20 tick 自删。
   防御线里对应的守卫是 `ClientAuthorityEvents` / `ClientIndexEvents` / `ClientLevelRemoveGuardMixin` 等，
   要改就在那条线里改。

### 0.4 本会话新增的五条规则与防御线的冲突（移植前必读）

| 本会话新增 | 防御线已有 | 冲突结论 |
|---|---|---|
| `SavedDataGuard`（R3） | `HealthLedgerData`（账本按 UUID 存进 SavedData）、`SoulRegistry` | **不能移植**：会把账本本身删掉。要么放弃，要么只清"非本模组 SavedData"。 |
| `NbtScrub`（R1） | `putUUID(TAG_OWNER, …)`、`SoulRegistry` 投影键、`CompoundTagUuidGuardMixin` | **需先补白名单**：现在会误删 `TAG_OWNER` 一类自有键。 |
| `markDirtyIfClientStale`（S1） | `RawHealthSync` + `ServerboundResyncPacket`（diag 里 `rawSync{resync=N}`） | **重复**：必须先读 `RawHealthSync` 再决定合并方式。 |
| `FlagGuard`（R2） | `BlindFieldShadow`（白名单 4 个原版字段） | **重叠**：应合并进 `BlindFieldShadow`，不要并列两套每 tick 复位。 |
| `EntityAllyMixin`（R9） | `GolemFriendlyFire` 用 `isAlliedTo` 做友伤判断 | **语义冲突**：需先确认友伤语义再移植。 |
| `MotionGuard`（R7）/ `DataGuard` 批量（R8） | 无等价物 | 冲突最低，移植后需与 `Watchdog`/`SanctuaryMaintain` 的节奏对齐。 |

> 本会话写进本目录 `src/` 的这批代码**只在本目录编译通过**；搬到防御 worktree 时已全部撤回，未留在那条分支上。

---

## 1. 证据链

### 1.1 源码 ⊂ 部署 jar

> **2026-12-01 更正（重要）**：本节原来说"仓库源码落后于 jar"，**这是错的**。
> 真实情况是**同一仓库的三个 worktree/分支**，我当时只在 `experiment/background-refraction` 里看：
>
> | worktree | 分支 | 内容 |
> |---|---|---|
> | `golems_arsenal`（本目录） | `experiment/background-refraction` | 武器/光影实验线，只带旧版防御子集 |
> | `golems_arsenal-generic` | `defense/generic-t1`（880d91d） | **防御主线**：`WorldIndexGuard`/`DataWriteGuard`/`ProtectedEntityPolicy`/`BlindFieldShadow`/`SoulRegistry`/`SynchedDataGuardMixin`/`CompoundTagUuidGuardMixin`/`ToaruProbe`，以及内联的 `/ga guard diag`（`writeBypass{…}`/`rawSync{…}`）和 `release/install-to-testpack.ps1` |
> | `golems_arsenal-testbench` | `testbench` | 私有测试台 |
>
> 所以 jar 与源码是对得上的，只是**不在同一个 worktree**。下面这张"差异表"只对本目录成立，
> 不能当作"仓库没有实现"的证据。

| 证据 | 内容 |
|---|---|
| mixin 清单差异 | 仓库 `src/main/resources/golems_arsenal.mixins.json` 列 36 个 mixin；jar 内的同名文件列 **50+**，多出 `SynchedDataGuardMixin`、`LivingEntityClientDeathGuardMixin`、`LivingEntityDieGuardMixin`、`ClientboundSetEntityDataGuardMixin`、`ClientboundRemoveEntitiesPacketGuardMixin`、`ClientboundEntityEventGuardMixin(+Accessor)`、`ClientLevelRemoveGuardMixin`、`ClientLevelAddBypassMixin`、`ClientCustomPayloadGuardMixin`、`EntityAddedToWorldGuardMixin`、`EntityVisibilityGuardMixin`、`LivingEntityVisibilityTickMixin`、`PersistentSectionRemovalGuardMixin`、`AbstractGolemOnRemoveGuardMixin`、`AbstractGolemToItemRecoveryMixin` |
| 类文件差异 | jar 内有 `a_silly_cat/golems_arsenal/guard/sanctuary/DataWriteGuard.class`（3,913 B）；`src/main/java` 下 **无此文件** |
| 方法差异 | jar 的 `Anchor` 有 `isProtectedForContainer(Entity)`、`isProtectedEntityId(int)`、`isSealedId(int)`、`consumeClientRemoval(int)`；仓库 `Anchor.java` 全无（grep 0 命中）；仓库也没有 `ProtectedEntityPolicy` 类 |
| 构建产物 | `build/libs/` 最新是 `golems_arsenal-0.3-v3-20261117.jar`（11-17），根本没有 11-30 的产物 |
| diag 字段差异 | jar 的 `/diag` 会打印 `liveGolems / terminalRestore / writeBypass / rawSync / reflectGate / datawrite / authority`；这些字面量在本仓库 `src/` **一个都不存在**（grep 0 命中），只有 `agentProtected` 对得上 |
| 反证 | 用 `javap -v` 读 jar 内 mixin，注解表（`@Mixin`/`@Inject`/`@ModifyVariable` 的目标方法名）都在，不是伪造/占位 |

> 结论：**不要从本仓库 `src/` 推断线上行为**。要么先把 jar 反编译回来（`javap -p -c`/CFR），
> 要么把 jar 当唯一事实源。本文件凡是描述"客户端守卫"的内容，都是从 jar 字节码读出来的。

### 1.2 最近一轮运行日志（2026-11-30 22:14–22:19）

| 计数 | 值 | 说明 |
|---|---|---|
| `[toaru] mode=EXECUTION result=...[status=INCOMPLETE, removedFromWorld=false] raw 100.0 -> 0.0` | 3 次 | 移除被拦，但 raw 被写成 0（toaru 自己的探针打印） |
| `HEALTH_TAMPER_REPAIRED` | **1116** | 账本每 tick 把 raw 修回去，说明 raw **被持续清零**（不是一次性） |
| `[DamageAdmission]` | **1**（`fantasy true-damage adapter registered`） | 整场战斗没有任何准入判定日志 |
| `DATAWRITE`（jar 的 `DataWriteGuard`） | 14 | 这一层有命中，但显然没覆盖全部写入点 |
| `SECTION-DENIED` / `INDEX-DENIED` / `removal rejected` | 148 / 6 / 8 | 服务端移除链确实被拦 |
| `client_remove_blocked` | 4 | jar 里的客户端移除守卫有 4 次命中，但不够 |
| `[SanctuaryAgent] WARN guarded-entity layer INACTIVE` | agent 日志 58 次（`active` 108 次） | 攻击者覆写 `GuardedEntity` 的那层权威**在本轮没生效** |
| `[SanctuaryAgent] retransformed hostile classes=0 modified=0` | 每次启动都是 0 | 加载期之外没有任何类被拦到（§8.1） |

### 1.3 toaru 侧写血的三条路径（反编译源码为证）

> ⚠ 本节只覆盖 **A 类（血量/死亡）**。toaru 共 **76 个 mixin**，完整七类注入面（容器直取 / tick 调度 /
> 客户端 id / 呈现接管 / 对我们守卫的反制）见
> [`TOARU-ATTACK-SURFACE-2026-11-30.md`](TOARU-ATTACK-SURFACE-2026-11-30.md)；明细表在 `TOARU-SURFACE-AUTO.md`。

`_toaru_alive/src/GungnirLivingEntityMixin.java`、`_toaru_mxsrc/dev/othinus/toaru/mixin/GungnirSynchedDataMixin.java`：

1. **每 tick 复写**：`toaru$maintainTerminatedState(...)`（`GungnirLivingEntityMixin.java:227-233`）
   → `toaru$isTerminated()` 为真就 `toaru$forceZeroHealth()`（`:126-131`）
   → `((GungnirHealthStorage) entity.m_20088_()).toaru$writeHealth(f_20961_, 0.0F)`。
   **这一条解释了 1116 次修复**：不是打一次，是被终结标记后每 tick 重写。
2. **直写血格**：`GungnirSynchedDataMixin.toaru$writeHealth(...)`（`GungnirSynchedDataMixin.java:44-56`）
   取出该 accessor 的 `DataItem`，强转成它自己的 `GungnirHealthCell`，调
   `cell.toaru$writeHealthValue(value)`。**它不经过 `DataItem.setValue`**，所以
   `HealthDataItemSealMixin`（`src/main/java/.../mixin/HealthDataItemSealMixin.java:26-33`，
   `@Inject(method="setValue", HEAD, cancellable)`）**看不见它**。
3. **改 set 的入参**：`GungnirSynchedDataMixin` 还在
   `set(EntityDataAccessor, Object, boolean)` 上用 `@ModifyVariable(HEAD)` 强行把血量改成 0
   （`toaru$keepHealthZero`，`:104-119`）。这条会被 jar 里的 `SynchedDataGuardMixin` 在 `HEAD` cancel 掉
   （`javap` 显示它注入 `m_135381_` 与 `m_276349_`，判据是 `DataWriteGuard.denyDataWrite`），
   但只要 1 和 2 在，这条路拦不拦都无所谓。

---

## 2. 部署形态与启动链

```
PCL/整合包
└─ 1.20.1-Forge_47.4.20 (integrated server = 同一 JVM)
   ├─ mods\golems_arsenal-c2c3-forceregister.jar      ← 真正的线上产物（含 agent jar 与 native payload）
   │   ├─ src/main/resources/sanctuary-agent.jar      ← agent（挂在 -javaagent / self-attach）
   │   ├─ sanctuary-win-x86_64.arcane                 ← native（JNI 表桩 + vault + JVMTI 探针）
   │   └─ golems_arsenal.mixins.json                  ← 50+ mixin（mod 层守卫）
   ├─ toaru-runes-0.30.5-1.20.1.jar                   ← 攻击方：mixin 进原版类
   ├─ modulargolems-2.7.7.jar                         ← 宿主（GuardedEntity 的 getHealth/setHealth 是 final）
   └─ sanctuary-agent.log / logs\latest.log           ← 两套日志，别混
```

- agent 入口：`premain` / `agentmain`（`SanctuaryAgent.java:30-38`），`agentmain` 会写
  `sanctuary-agent-entered.txt`（本轮 `22:15:20 pid=26036`）→ **本轮是运行期 attach，不是 -javaagent**。
- bootstrap 层：`appendBootstrapStub` 把只含 `GuardRuntime` + `Quarantine*` 的
  `sanctuary-bootstrap.jar` 塞进 bootstrap classpath（`SanctuaryAgent.java:704-723`），
  因为补丁代码跑在 ModLauncher 的 TransformingClassLoader 里，看不到系统类加载器。
- transformer 注册：`inst.addTransformer(transformer, true)`（`SanctuaryAgent.java:69`），
  每次 retransform 前用 `TransformerPriority.pinToHead()` 抢链头（`:688-702`）。
- mod 侧在 `ServerStartedEvent` 调 `AgentBootstrap.armWatch()`（`Sanctuary.java:79`），
  **但 `armWatch` 里所有周期重打线程都被注释掉了**（`SanctuaryAgent.java:528-540`）。

---

## 3. 判据与状态（所有门共用的那一套）

| 状态 | 位置 | 写入方 | 语义 |
|---|---|---|---|
| `GuardRuntime.PROTECTED`（UUID 集合） | `GuardRuntime.java:284-291` | mod → `AgentBridge.protect()` | agent 侧"这是受保护傀儡"的唯一判据 |
| `GuardRuntime.EXEMPT` | `:745-781` | mod | 所有门的统一判据 `isExempt(entity)` |
| `GuardRuntime.SEALED_HEALTH` | `:1981-1993` | mod 每 tick `sealHealth` | 血量真相；`getHealth` 只读它 |
| `Anchor`（server 侧注册表） | `guard/sanctuary/Anchor.java:69-183` | `EntityJoinLevelEvent` | 活体快照、重建、`liveSnapshot()` |
| `HealthLedger`（每实体账本） | `guard/HealthLedger.java:337-377` | `LivingDamageEvent` | `expectedOf()`；只被"准入过的伤害"扣 |
| `DamageAdmission.SEALED`（DataItem 身份表） | `compat/artifact/DamageAdmission.java:401-434` | `Sanctuary.onJoinLevel`（`:97`） | `DataItem#setValue` 封条的反查表 |
| `SanctuaryScopes`（线程级作用域） | `guard/sanctuary/SanctuaryScopes.java:31-151` | mixin | `inDeath/inLoad/inInternal/isAdmitted`，**全部是放行口** |
| `SanctuaryMode` | `Sanctuary.java:107-179` | 配置/命令 | `OFF / SHADOW / ENFORCE` |

**"受保护"的实际定义**（`DamageAdmission.java:72-84`）：

```java
public static boolean isProtected(LivingEntity entity) {
    if (!enabled() || entity == null || entity.level().isClientSide()) return false;   // ← 客户端恒 false
    if (!(entity instanceof AbstractGolemEntity<?, ?> golem)) return false;
    return !Config.DAMAGE_ADMISSION_OWNED_ONLY.get() || golem.getOwnerUUID() != null;
}
```

两个后果：客户端一律不保护；**没有主人的傀儡一律不保护**。

---

## 4. 防御现状总表（按层，标注"真防御/辅助/死代码"）

### 4.1 mod 层（jar 有的按 jar 记，只有源码的按源码记）

| 子系统 | 入口 | 判据 | 现状 |
|---|---|---|---|
| 伤害裁决 `Sanctuary` | `LivingAttackEvent` HIGHEST（`Sanctuary.java:152-179`） | `SourceKind` 分类 + `SanctuaryRules` | 真防御；本轮命中 `rejected kind=OPERATION` ×2 |
| 死亡否决 | `LivingDeathEvent` HIGHEST（`:102-125`） | 账本 `expectedOf > 1` | 真防御，`death_prevented` ×4 |
| 伤害准入 `DamageAdmission` | `setHealth` / `SynchedEntityData#set` / `DataItem#setValue` 的 mixin | `allowHealthChange`（`:162-211`） | 半真：**判据被 `isHostModWrite` 与作用域放宽**（§7.2） |
| 血量账本 `HealthLedger` | `LivingDamageEvent` LOWEST + 每 tick audit（`:197-300`） | `expected` vs `raw` | 只记 + 回写；`HEALTH_TAMPER_REPAIRED` 已打 1116 次 |
| 收敛 `DataGuard` | `ServerTickEvent` END（`DataGuard.java:57-72`） | `expected` vs `raw` | 真（每 tick 拉回）；**默认只统计 entity data，不回写**（`:132-147`） |
| 移除 `RemovalGuard` | `setRemoved/remove/discard` 的 mixin + 事件 | reason + 回收窗口 | 真；本轮 `removal rejected` ×8 |
| 索引 `IndexGuard` | `ClassInstanceMultiMap / EntityLookup / EntityTickList / EntitySection` mixin | 受保护实体 | 真；`INDEX-DENIED` ×6、`SECTION-DENIED` ×148 |
| 身份 `IdentityGuard` | 拦下移除时轮换 UUID | `IdentityGuard.java` | 真；但会把日志节流键打散（§9 备注） |
| 属性 `AttributeGuard` | `AttributeInstance` mixin | 绑定过的 MAX_HEALTH 实例 | 真（`ATTRIBUTE_BASE_BLOCKED` 等） |
| 磁盘 `DiskShield` | `WatchService` + 清单 | size+mtime+SHA1 | 辅助；**别默认给 jar 打只读**（旧文档已踩过） |
| 读侧 `ReadShield` / `Projection` | `getHealth` 读值改写 / 封印态 | — | 辅助；`Projection` 默认 `SEALED`，战斗态要 `normal` |
| 客户端守卫（见 4.4） | jar 独有 | `Anchor.*` | **源码缺失** |

### 4.2 agent 层（`sanctuary-agent/src/`，真实生效面很窄）

`transform()` 的实际分支（`SanctuaryTransformer.java:520-687`）：

| 分支 | 触发条件 | 现状 |
|---|---|---|
| `SelfGuard.intercept` | 永远第一个（`:528`） | 只 pin，不还原（`armSelfPin()` 无调用者） |
| JDK 反射门 | 类名是 `java/lang/reflect/Method` / `Field`（`:536`） | **真**，启动时显式 retransform 两个 JDK 类 |
| `BODY_REPLACE`（整方法体替换） | `net/minecraft/world/entity/LivingEntity#getHealth/isAlive/isDeadOrDying/setHealth`（`:96-102`） | **真**（`body-replace retransformed=1`）；但**被 `GuardedEntity` 的 final 覆写绕开**（§7.1） |
| `GUARDED_REPLACE/ADD` | 类名 == `dev/xkmc/modulargolems/content/entity/common/GuardedEntity`（`:131-148`） | **本轮 INACTIVE**（没人 retransform 它，§7.1） |
| `VANILLA_GATES` | Map 为空（`:747-750`） | **死代码**：`guardDataItem/blockRemoval/blockIndexRemoval/blockHurt/scrubSpawnTag` 无调用点 |
| `rules` / `headPatch`（`block()` 入口门） | `rules` 从未 `put`（构造器注释 `:402-407`） | **死代码**：`/ga guard toaru` 里 `DENIED` 行是历史构建的遗留 |
| `FieldWriteVisitor` | `hostile == true`（`:551`、`:634-637`） | 唯一在跑的写/调用门，覆盖面见 §7.3 |
| `ENTRY_TRACE` | `TRACE` 为空集合（`:228`） | 死代码 |

`hostile` 的判定（这是全部问题的根）：

```java
boolean hostile = isHostile(className)                                     // 只有 GuardRuntime.TARGETS（mod 扫描推送）
        || (isModClass(domain) && !GuardRuntime.isExcludedDotted(...));    // 或 /mods/ 下的 jar
```
- `isHostile` 的前缀表 `HOSTILE = {}`（`:44`）已清空；真正的来源是 mod 侧扫 jar 推来的 `TARGETS`。
- `isModClass` 要求 code source 路径含 `/mods/`，并且**先过 `SKIP_JARS` 白名单**（`:50-54`，11-30 新增，
  含 `modulargolems / l2* / jei / jade / curios / embeddium / oculus / ysm`）。
- 过了 `hostile` 还有常量池预筛：不含 `INTEREST_NEEDLES`（`f_135391_`、`f_19825_`、`m_142036_` …，
  `:382-397`）就直接 `return null`（`:564-568`）。
  **注意：`setHealth/remove/discard/kill/die` 的调用包装装不装，取决于这个类有没有提到那几个字段名。**

### 4.3 native 层

| 组件 | 作用 | 现状 |
|---|---|---|
| `sanctuary_jvmhook.c` JNI 表桩 | 换掉 `SetObjectField/SetFloatField/SetDoubleField`，回调 `GuardRuntime.nativeFieldWrite` | 已装（`native hook loaded=true installed=true`），但只覆盖 3 个函数、fail-open |
| `sanctuary_jvmhook.c` JVMTI 表门 | 拦 `RedefineClasses/RetransformClasses/AddCapabilities` | **永不安装**：`g_vm` 只在 `Agent_OnAttach` 赋值，`install()` 路径下恒 NULL（`c:204`） |
| `sanctuary_vault.c` | 双副本 + FNV 校验 + VEH 篡改计数 | 只存 selftest 的 16 字节；**没有 Java 读写 API** |
| `supervisor/AuthorityServer` | 进程外权威 + HMAC 帧 | 设计完整，**无人启动、无人连接** |
| `NativeProbe`（JVMTI redefine 通道） | 给 Quarantine/SelfGuard 用 | **类不存在**（`SanctuaryAgent.java:657-661` 反射查找恒失败 → 恒 -1） |

### 4.4 jar 独有、源码缺失的客户端/数据面守卫（按字节码读）

| 类 | 目标 | 注入点 | 作用 |
|---|---|---|---|
| `SynchedDataGuardMixin` | `SynchedEntityData` | `m_135381_`(set) / `m_276349_`(assignValue) `HEAD` cancellable | 受保护实体的数据写一律 cancel，判据 `DataWriteGuard.denyDataWrite(entity, accessor, site)` |
| `DataWriteGuard` | — | — | `Anchor.isProtectedForContainer(entity)` + 只认 `DATA_HEALTH_ID`（`f_20961_`）；计数 + `DATAWRITE-DENIED` 日志 |
| `ClientboundSetEntityDataGuardMixin` | `ClientPacketListener` | `m_6455_` `MODIFY_VARIABLE` | 从发包里**剥掉血量条目**，客户端看不到 0 |
| `ClientLevelRemoveGuardMixin` | `ClientLevel` | `m_171642_` `HEAD` cancel | 客户端不执行移除；判据 `Anchor.consumeClientRemoval / isProtectedEntityId / isSealedId` |
| `LivingEntityClientDeathGuardMixin` | `LivingEntity` | `m_8119_` `TAIL` | 每 tick 清 `f_20919_`(deathTime) / `f_20890_`(dead) → **不播死亡动画** |
| `EntityVisibilityGuardMixin` | `Entity` | tick TAIL / `isInvisible` / `isInvisibleTo` / interact | 强制可见、可交互；`ProtectedEntityPolicy.readAlive/readVisible` |
| `PersistentSectionRemovalGuardMixin` | `PersistentEntitySectionManager$Callback` | `m_142472_` `HEAD` cancel | 区块级销毁也拦 |
| `HealthDataItemSealMixin`（源码有） | `DataItem` | `setValue` `HEAD` cancel | 只拦 `setValue`，**拦不住直写字段**（§1.3-2） |

---

## 5. 常见误解（先纠正，再谈改造）

1. **"字段门在拦 `DataItem.value`"** —— 只在 **mod 类**的 `PUTFIELD` 上拦（`FieldWriteVisitor`）。
   原版类里的写（toaru 的 mixin 全部属于此类）一个都拦不到。
2. **"`block()` / Rule 入口还在生效"** —— `rules` 表为空，`block()` 无调用点。
   `/ga guard toaru` 里的 `DENIED ...` 是旧构建日志，不要拿它当现在的证据。
3. **"`VANILLA_GATES` 只是暂时撤销"** —— 是空表，而且 `hasVanillaGates()` 为 false 时
   `startVanillaRegate` 会直接跳过（`SanctuaryAgent.java:474-478`）。要恢复必须重写插入逻辑（§8.2）。
4. **"agent 会周期性重打，被恢复了也会补回来"** —— 周期线程全注释（`:528-540`），
   `startRestoreKiller` 定义了但**无人调用**（`:238`）。现在只有 `SelfGuard` 的 pin 还留着。
5. **"客户端也在保护"** —— 源码里 `isProtected` 客户端恒 false、`sealHealthItem` 客户端直接 return；
   客户端守卫只在 jar 里，源码没有。
6. **"账本会把血修回去，所以没问题"** —— 修回去的是服务端 `DataItem`，**下不发**（§7.4）。

---

## 6. 写入口覆盖矩阵（谁在写 / 谁看得见 / 结论）

| 写入路径 | 层 | 现有拦截 | 有效？ |
|---|---|---|---|
| `LivingEntity#setHealth(F)` | 原版方法 | agent `BODY_REPLACE` + `bodyGuard`（`SanctuaryTransformer.java:1038-1075`）+ mod mixin `GuardedEntitySetHealthGuardMixin` | **对傀儡无效**：`GuardedEntity` 覆写并 final（`§7.1`），虚分派进宿主实现 |
| `SynchedEntityData#set(accessor, v)` | 原版方法 | jar 的 `SynchedDataGuardMixin`；mod 的 `SynchedEntityDataHealthAdmissionMixin` | 部分（toaru 的 `@ModifyVariable` 会先改值，但被 cancel 掉）；**mod 侧依赖 `isProtected`，客户端恒 false** |
| `assignValue`（客户端收包） | 原版方法 | jar 的 `SynchedDataGuardMixin`（源码缺失） | 只在 jar 里有效；本轮 `assign=0`（`DataWriteGuard` 计数），说明这条没被触发 |
| `DataItem#setValue(Object)` | 原版方法 | `HealthDataItemSealMixin`（源码有，jar 有） | **只对调 `setValue` 的写入方有效**；toaru 直写字段 |
| `SynchedEntityData$DataItem.f_135391_`（直写字段） | 字段 | agent `FIELD_RULES` + `FieldWriteVisitor`（仅 mod 类） | **无效**：写入方在 `SynchedEntityData` 内部（原版类） |
| `Entity.f_19825_/f_146795_/f_146801_/isAddedToWorld` | 字段 | 同上 | 仅 mod 类有效 |
| 反射 `Field.setFloat` | JDK | agent JDK 门 + `reflectSetFloat` | 有效（mod 类调用点 + JDK 入口双保险） |
| `Unsafe.putFloat` / `VarHandle.set` | JDK | `unsafePutX` / `varHandleSet` | 有效（同样是**调用点**替换，非 mod 类不换） |
| `remove/setRemoved/discard/kill/die` | 原版方法 | `callRemove/callSetRemoved/...` | 仅 mod 类调用点；`Entity.toaru$finishWorldRemoval` 在原版类里 → 看不见，靠 mixin 层兜 |
| `ClassInstanceMultiMap/EntityLookup/EntitySection` 摘除 | 原版 | mod 层 mixin（`IndexGuard`）+ `SECTION-DENIED` | 有效（本轮 148 次） |
| 客户端 `ClientLevel#removeEntity` | 原版 | jar 的 `ClientLevelRemoveGuardMixin` | 只在 jar；本轮命中 4 次仍不够（§7.5） |
| 每 tick 复写（toaru `maintainTerminatedState`） | 原版 tick 内的 mixin | **无** | **无效**：只能靠账本每 tick 回写，且回写不下发 |

---

## 7. 为什么"看不见 / 拦不住"（逐条给机制）

### 7.1 `GuardedEntity` 权威层没打上，父类的门被虚分派绕过

- 该层设计就是"怕 toaru 注入父类，所以在**子类**上换 `getHealth/setHealth` 并补 `isAlive/isDeadOrDying` 覆写"
  （`SanctuaryTransformer.java:117-148`）。
- 但 `GuardedEntity` 只会在**类加载时**经过 transformer；本轮是运行期 attach，类早就加载完了。
  唯一的补救入口 `retransformHostile` 只挑 `isHostile(name)` 的类（`SanctuaryAgent.java:587-601`），
  `GUARDED_ENTITY` 不在 `TARGETS` 里 → 永远不会被选中 → `armWatch` 启动时打 `WARN ... INACTIVE`
  （`SanctuaryAgent.java:517-527`，本轮 58 次）。
- 后果：`net.minecraft.LivingEntity#setHealth` 的 `bodyGuard` 对傀儡**根本不会执行**
  （宿主 `GuardedEntity#setHealth` 是 final 覆写，直接吃掉分派）。

### 7.2 准入判据里的"可信调用者"把混合作者当成原版

`DamageAdmission.allowHealthChange`（`:162-211`）的放行顺序：

```java
if (amount >= raw - EPS) return true;                     // 只拦下降
if (inLoad() || inDeath()) return true;                   // 读档 / 死亡栈
if (inInternal()) return true;                            // 我们自己的写
if (isAdmitted(entity)) return true;                      // 已准入的 hurt 窗口
if (isHostModWrite()) { logAllowed(...); return true; }    // ← 关键
```

而 `isHostModWrite()`（`:252-268`）判断"宿主帧的上一层是不是可信"用的是：

```java
private static boolean isTrustedHostCaller(String cls) {
    return cls.startsWith("dev.xkmc.modulargolems.") || cls.startsWith("dev.xkmc.l2")
        || cls.startsWith("net.minecraft.") || cls.startsWith("net.minecraftforge.")
        || cls.startsWith("com.mojang.") || cls.startsWith("java.") || cls.startsWith("sun.")
        || cls.startsWith("org.spongepowered.");
}
```

**toaru 的代码被 mixin 合并进 `net.minecraft.world.entity.Entity` / `SynchedEntityData` 之后，
它的帧名就是 `net.minecraft.*`**（日志里的 `Entity.toaru$finishWorldRemoval` 就是实例）。
于是"外部模组驱动宿主 API"这条判定被绕成"宿主自己驱动"，放行且**只打 `allowed` 日志**——
这就是"攻击没被看见"的直接原因。

### 7.3 覆盖面是"jar 白名单 + 字段名预筛"，不是"行为"

- `SKIP_JARS`（`:50-54`）把宿主、l2 全家、JEI、Jade、Curios、Embeddium、Oculus、YSM 整包排除；
- `isExcludedDotted`（`GuardRuntime.java:666-673`）再排除 `net.minecraft.*`、`dev.xkmc.modulargolems.*`；
- 剩下还要过 `INTEREST_NEEDLES` 常量池预筛（`:564-568`）；
- 最后 FieldWriteVisitor 只改**这个类自己的** `PUTFIELD` / 若干 `INVOKEVIRTUAL`。

任何一条"把写操作搬到原版类里"的 mod（mixin/ASM/coremod 都算）都同时满足：不是 mod 类、
不进白名单判定、不需要常量池命中——**四道门一起失效**。

### 7.4 修好了也不下发：`writeRawHealth` 只改了 `DataItem.value`

`DamageAdmission.writeRawHealth`（`:304-324`）→ `writeItemValue`（`:343-365`）：

```java
dataItemValueField.set(item, value);              // f_135391_
dataItemDirtyField.setBoolean(item, true);        // f_135392_ (DataItem.dirty)
if (synchedDirtyField == null) { ... findField(f_135348_) ... }   // ← 取到了字段
return true;                                      // ← 但从来没有 setBoolean 到 f_135348_
```

原版 1.20.1 的 `SynchedEntityData#packDirty()` 先看自身的 `dirty`（`f_135348_`）再遍历 item，
而 `f_135348_` 只有 `set(...)` 会置真。**按这条语义，账本修回去的值不会被打包发给客户端**
（`ServerEntity` 拿不到 dirty）。这与"服务端 raw 已修、客户端模型照样消失"完全吻合。
> 标记为**强怀疑**：需要一次实测确认（修复后 `/ga guard dump` 看服务端 raw，再看客户端血条是否同步）。
> 修法只有一行：在 `writeItemValue` 里把 `synchedDirtyField.setBoolean(data, true)` 写上（需要把 `data` 传进来）。

### 7.5 客户端：判据恒 false + 封条不登记

- `isProtected` 客户端直接 false（`DamageAdmission.java:73`）；
- `sealHealthItem` 客户端直接 return（`:410-412`）；
- 所以 mod 层所有血量门在客户端都是"放行"；
- 客户端能拦的只有 jar 里的 `ClientLevelRemoveGuardMixin` / `LivingEntityClientDeathGuardMixin` /
  `ClientboundSetEntityDataGuardMixin`，而它们的判据是 `Anchor.isProtectedEntityId(int)` /
  `consumeClientRemoval(int)` / `ProtectedEntityPolicy.*`——**这些方法在仓库源码里不存在**，
  无法维护、无法确认其键（实体 int id）在 UUID 轮换/重进世界后是否还有效。
- 客户端仍出现"模型消失"，最可能是这三条之一：判据键失效、`deathTime` 在 `TAIL` 之前已经推进过、
  或服务端把实体从追踪列表摘掉后发了 destroy 包（`ClientboundRemoveEntitiesPacketGuardMixin` 本该拦）。

### 7.6 其它结构性漏洞（同样以代码为证）

| # | 问题 | 位置 |
|---|---|---|
| a | 无主傀儡不受保护（`OWNED_ONLY` 默认 true） | `DamageAdmission.java:80` |
| b | `global_ban` 打开会把**所有**目标打成 DENIED（连原版怪都算） | `GuardRuntime.java:196-216` |
| c | 计数/节流键用 UUID，身份轮换后节流失效 → 日志爆炸（1116 条那种） | `HealthLedger.log`、`DamageAdmission.log` |
| d | `Scrubber` 只清 `static Map/Collection` 里的墓碑，且只对"被改过的类 ∪ TARGETS"生效 | `Scrubber.java:171-180` |
| e | `Quarantine` 只标"外来 mod 帧"，`a_silly_cat.golems_arsenal.` 整包被跳过（测试刺激自己不会被标） | `Quarantine.java:174-188` |
| f | JNI 表桩 fail-open：取不到策略就放行 | `jvmhook.c:43-57` |
| g | `vault` 没有读写 API，金库存不了账本 | `sanctuary_vault.c`（无 JNI 导出） |

---

## 8. 下一轮做什么

> **2026-12-01 重修**：本节原来的 P0-1..P0-5（"找回源码 / 重写 VANILLA_GATES / 补打 GuardedEntity …"）
> 是按"仓库里没有防御实现"写的，**前提错误，整节作废**。正确顺序见 §0.4 与下面这段：
>
> 1. 在 `golems_arsenal-generic`（defense/generic-t1）里先读 6 个已有模块：
>    `RawHealthSync`、`BlindFieldShadow`、`HealthLedgerData`、`SoulRegistry`、`GolemFriendlyFire`、`GuardCommand.diag`。
> 2. 按冲突表落地：**R7/R8**（低冲突）→ **R9**（先核对友伤语义）→ **R2 合并进 `BlindFieldShadow`** →
>    **R1 先补白名单**（`TAG_OWNER` 等）→ **R3 放弃或严格排除自家 SavedData**。
> 3. 出包：`gradlew build` → `release/install-to-testpack.ps1`（它会备份到 `mods-backup` 并保持现有文件名）。
> 4. 本目录（experiment）里为验证写的代码**不要**当作防线基线；它只证明"规则能编译、能挂上"。

### 8.0 旧计划（已作废，仅存档）

> 2026-11-30 第二轮读完 toaru 的权威状态（`GungnirLedger`/`GungnirLineage`/`GungnirSessionGuard`/`WeakIdentitySet`/
> `GungnirDeathPayload`）后，**对策已单独成文**：
> [`TOARU-COUNTER-DESIGN-2026-11-30.md`](TOARU-COUNTER-DESIGN-2026-11-30.md) 里的 **R1–R6**（全部写成结构规则，不点名 mod）。
> 下面 P0-1..P0-5 是实现 R1–R6 的必要前置。

### P0-1 找回源码（不动逻辑）—— **已完成（2026-11-30）**

1. ✅ 已反编译到 `build/recover-1130/src/`：**322 个 java**，含
   `DataWriteGuard`、`ProtectedEntityPolicy`、`SynchedDataGuardMixin`、`ClientLevelRemoveGuardMixin`、
   `LivingEntityClientDeathGuardMixin`、`ClientboundSetEntityDataGuardMixin`、`ClientboundRemoveEntitiesPacketGuardMixin`、
   `ClientboundEntityEventGuardMixin(+Accessor)`、`EntityVisibilityGuardMixin`、`PersistentSectionRemovalGuardMixin`、
   `CompoundTagUuidGuardMixin`、`LivingEntityDieGuardMixin`。
   工具：`.tmp-tools/vineflower.jar`；用法 `java -jar .tmp-tools/vineflower.jar <jar|dir> <out>`。
2. ✅ toaru 侧补齐 17 个未反编译的 mixin → `_toaru_mxsrc2/`（Ascension×7、Duality×3、Tree×4、Mimir、
   ProgressionCombat、plugin），注入面清单由 `tools/toaru_surface.py` 生成。
3. ⏳ 仍要做的：把回收代码**人工回填** `src/`（Vineflower 对 mixin 注解/泛型/record 有偏差），
   然后 `gradlew --offline compileJava` + 比对类清单与 `mixins.json` 条目数。

### P0-2 恢复"能看见原版类里的写"（核心，不加新架构）
- 重写 `VANILLA_GATES`，但**不要**用 `COMPUTE_FRAMES`（这是 2026-11-11 撤掉它的原因：
  `AGENT-AUDIT-2026-11-12.md:138-147` 记录 AV retransform + G1 时崩 JVM）。
  可行做法：对**小类**用整方法体替换（本仓库已有 `replaceBody`/`emitSimpleCall` 模式，零跳转、只要 `COMPUTE_MAXS`）：
  - `net/minecraft/network/syncher/SynchedEntityData$DataItem#setValue(Object)` →
    `GuardRuntime.dataItemSetValue(this, value)`（内部判定 + 直接写字段）；
  - `SynchedEntityData#set(accessor, v)` / `assignValue(...)` → 转调静态门（或继续用 jar 里的 mixin，二选一，别两套并存）；
  - `net/minecraft/world/entity/Entity#setRemoved(Reason)` / `onRemovedFromWorld` 同样处理。
- 配套：`SanctuaryTransformer.transform` 里对这几个类**无条件 `forced`**（不进 `noPatchHash` 负缓存）。
- 这一步做完，`guardDataItem/blockRemoval/...` 才重新有调用点，`DATA-DENIED` 才会重新出现。

### P0-3 让 `GuardedEntity` 层真的打上
- 在 `armWatch()` / `armTargets()` 里显式把 `SanctuaryTransformer.GUARDED_ENTITY` 加进 retransform 批次
  （现在只有 `hasBodyReplace` 的类会被补打，`SanctuaryAgent.java:380-398`）。
- 打完必须校验：`modifiedClassNames().contains(GUARDED_ENTITY)`，否则继续 WARN（保留现有告警）。

### P0-4 把"每 tick 复写"这条打掉
- toaru 的终结状态是每 tick 重写（§1.3-1），只靠回写永远打平不赢。
- 两条可选：
  1. 在 `SynchedEntityData$DataItem` 的 `GungnirHealthCell.toaru$writeHealthValue` 落点上做**字段级**门
     （方法体替换后用 `GuardRuntime` 判"受保护 + 血量槽"→ 丢弃）；
  2. 或每 tick 清攻击方状态：`IdentityGuard`/`Anchor` 已有轮换与快照，新增"检测到 `terminated` 标记就复位"，
     并计入 `IDENTITY-ROTATED` 统计（比抢写更省 CPU）。
- 注意：不要再用"每 tick 写 raw"作为主手段——那是 §7.4 的下发缺口。

### P0-5 修下发（一行）
- `DamageAdmission.writeItemValue` 里补 `synchedDirtyField.setBoolean(data, true)`（需要把 `SynchedEntityData` 传参），
  或改成 `SanctuaryScopes.runInternal(() -> data.set(accessor, value))`（但会被 `DataWriteGuard` 拦，
  要给内部写开白名单——jar 里已经有 `DATAWRITE-DENIED`，说明它默认拦所有写，包括我们自己的）。

### P1 判据收窄
- `isTrustedHostCaller` 去掉 `net.minecraft.* / java.* / sun.* / org.spongepowered.*`，
  改成"只信任宿主 jar 的 code source"（`SanctuaryTransformer.isHostJar` 已有同款判据，`:847-860`）；
- 或者更彻底：把"可信"从"栈上的类名"改成"**我们自己的作用域令牌**"（`SanctuaryScopes.inInternal()` 已经是这个方向），
  外部任何帧一律不放行。

### P1 客户端可维护化
- 把 jar 里那套客户端守卫收回源码后，统一判据到 `Anchor`（服务端 UUID + 客户端 int id 双键），
  并加一个 `/ga guard client` 自检：打印每个受保护傀儡的 `protected / sealed / deathTime / removed`。

### P2 收尾
- `Scrubber` 通用安全模式（旧文档一直挂着，`AGENT-AUDIT:524-548`）；
- `supervisor/AuthorityServer` 要么接线要么标记为"设计稿"；
- `Heartbeat`、`startRestoreKiller`、`startFastRegate`、`startVanillaRegate`：删除或接线，别留着当"看起来有"。

---

## 9. 旧文档勘误（按"文档断言 → 代码事实"）

> 本轮已**删除** 7 份与现行实现直接冲突的防御文档（清单与理由见 §9.1）。
> 下表出现的文件名就是这些被删文件的名字，仅作索引；内容可从 git 历史取回（`git show HEAD:docs/<文件名>`）。

| # | 旧文档断言（出处） | 代码事实 | 处置 |
|---|---|---|---|
| 1 | `VANILLA_GATES` 只含 4 个小类、`blockRemoval` 等"部分生效"（`AGENT-AUDIT-2026-11-12.md:83-99`、`:267-274`） | `VANILLA_GATES` 静态块为空（`SanctuaryTransformer.java:747-750`），5 个门无调用点 | 以本文 §5-2 为准 |
| 2 | agent `retransformed hostile classes=1129`、覆盖全部 mods（`AGENT-AUDIT:12-13`） | 本轮日志恒为 `0`；`SKIP_JARS` 又扩大了白名单 | 旧数据是特定构建，不再代表现状 |
| 3 | "hook 数 15 / 16 / 17"（`MOD-LAYER-ROUND:164`、`AGENT-AUDIT:26`、`:526`） | 源码 mixin 36 条、jar 50+ 条；`GuardCanary` 只查子集 | 改成"以 jar 的 mixins.json 条目数为准" |
| 4 | "mod 层防御已经做满"（`DEFENSE-LAYERS:14-25`、`HANDOFF-11-11:30-34`） | `GuardedEntity` 层本轮 INACTIVE、客户端判据恒 false | 用本文 §4 表格替代 |
| 5 | "`HealthDataItemSealMixin` 完全无效（AV 不调 setValue）"（`HANDOFF-11-08:100-101`） | 对 AV 成立，对 toaru 也成立（它直写 `GungnirHealthCell`），**但对"走 setValue 的写入方"有效** | 改成"只覆盖 `setValue` 路径" |
| 6 | "读侧掩护已实现"（`TOTAL-HOSTILITY:168`） | `GuardedEntityHealthReadMixin` 里 `if (false)`、`LivingEntityMaxHealthHideMixin` 里 `if (true)` 且未注册（`MOD-LAYER-ROUND:22-23`） | 以 MOD-LAYER 为准 |
| 7 | "DLL install 失败/已停用"（`TOTAL-HOSTILITY:176`、`HANDOFF-11-11:47`） | 11-30 起 `install()` 真的被调用，日志 `native hook loaded=true installed=true` | 更新为"已装；JVMTI 表门仍未生效" |
| 8 | "`supervisor` 是进程外权威" | 无启动者、无客户端（`AUTH <port>` 无人读） | 标为设计稿 |
| 9 | "`DISCARDED` 旧：一律放行"（`HANDOFF-11-11:60`） | `RemovalGuard` 现在默认拦 `DISCARDED`，只放行回收窗口（`MOD-LAYER-ROUND:41-47`） | 以 MOD-LAYER 为准 |
| 10 | "`Aegis` 是 L5 硬锁层"（`ATTACK-SURFACE-TESTPACK:127`） | 仓库无 `Aegis` 类；`hard_lock` 在 `Sanctuary` 里（`MOD-LAYER-ROUND:19`） | 名称统一为 `hard_lock` |
| 11 | 产物大小/版本一堆（`AGENT-AUDIT` 多行） | 线上是 `golems_arsenal-c2c3-forceregister.jar` 1,675,727 B | 本文 §1.1 替代 |
| 12 | "客户端也在防护"（隐含于 `HANDOFF-11-11:163` 的 `DATA-DENIED`） | 源码客户端判据恒 false；守护在 jar 里 | 见 §7.5 |

### 9.1 已删除的误导性文档（2026-11-30）

判据：**文档的中心结论与现行代码/日志相反**，且会被下一轮维护者当成"防线已经到位"的依据。删除的是文件，不是历史——全部在 git 里可恢复。

| 删除的文件 | 中心结论（错在哪） | 与代码冲突的点 |
|---|---|---|
| `docs/HANDOFF-2026-11-11.md` | "全封死 / mod 层是满的" | `GuardedEntity` 权威层本轮 INACTIVE（agent 日志 58 次 WARN）；客户端判据恒 false（`DamageAdmission.java:72-75`） |
| `docs/DEFENSE-LAYERS-2026-11-11.md` | 分层"做满"、`VANILLA_GATES` 有 4 个小类 | `VANILLA_GATES` 静态块为空（`SanctuaryTransformer.java:747-750`），5 个运行时门无调用点 |
| `docs/AGENT-AUDIT-2026-11-12.md` | "字段门生效但过宽 / `block*` 部分生效 / hook 15–17" | `rules` 表从未填充（`block()` 无调用点）；hook 数应以 jar 的 mixins.json 为准（源码 36、jar 50+） |
| `docs/ATTACK-SURFACE-2026-11-08.md` | `Aegis` 是 L5 硬锁层，且源码"已从字节码恢复" | `Aegis` 类不存在；硬锁实际在 `Watchdog`；恢复产物不在 `src/` |
| `docs/ATTACK-SURFACE-TESTPACK.md` | L0–L7 分层表（含 `Aegis`）与"每 tick 强制不变量已落地" | 同上；且"每 tick 不变量"只覆盖位置/血量两项（`DataGuard.java:79-148`） |
| `docs/TOTAL-HOSTILITY-2026-11-10.md` | "读侧掩护 ✅ 已实现 / native install 失败待测" | 读侧掩护被硬编码关闭（`GuardedEntityHealthReadMixin:61` `if(false)`、`LivingEntityMaxHealthHideMixin:39-42`）；11-30 起 `install()` 真的被调用 |
| `docs/HANDOFF-2026-11-08.md` | 旧交接（混合了已被后续推翻的 agent/native 判断） | 与 §4、§8 的全部结论冲突 |

**保留的旧文档**（与新结论不冲突，或本身就是纠正性文档）：
`MOD-LAYER-ROUND-2026-11-12.md`（"mod 层满"的纠正）、`DAMAGE-ADMISSION-2026-11-13.md`、
`COMBAT-RELEASE-2026-11-13.md`、`WEAPON-REFACTOR-2026-11-13.md`、
`THREAT-MODEL-MUGEN.md` + `-SUMMARY.md`（"同进程内没有绝对防御"与本轮结论一致）、
`DEFENSE-MODULE-DESIGN.md`（设计稿，已注明"未实现"）、以及全部非防御主题文档（武器/武学/MEK/光影/试炼等）。


---

## 10. 观测面（现在能用的）

**命令**（`base/command/GuardCommand.java`，jar 里的 diag 段源码待回收）
- `/ga guard status | watch | identity | toaru | dump N | projection | normal | hardlock`
- `/diag` 输出（jar 版）：`mode / agent / agentRuntime / quarantine / native / authority / liveGolems /
  sealed / terminalRestore / whyGone / writeBypass / rawSync / vault / dr / reflectGate / decoy /
  rehydrated / leaves / probe / reindexSkipped / datawrite`

**日志关键字**（区分来源）
| 前缀 | 来源 |
|---|---|
| `[Sanctuary]` | mod 层（`Sanctuary`/`RemovalGuard`/`IndexGuard`） |
| `[DamageAdmission]` | 写入口准入（`DamageAdmission`） |
| `[GuardAudit]` / `HEALTH_TAMPER_REPAIRED` / `UNEXPLAINED_HEALTH` | 账本（`HealthLedger`） |
| `[SanctuaryAgent]` / `DENIED` / `IDENTITY-BRIDGED` | agent（`GuardRuntime`/`SanctuaryAgent`） |
| `[toaru] ... raw X -> Y` | **攻击方自己打印**（探针读的是 raw，不是账本）。⚠ `ToaruProbe` 与 `/ga guard toaru` 已按「针对」细判删除，见 `TOARU-COUNTER-DESIGN` §0.3 |
| `DATAWRITE-DENIED` | jar 的 `DataWriteGuard` |
| `client_remove_blocked` | jar 的 `ClientLevelRemoveGuardMixin` |

**判读要点**
- `HEALTH_TAMPER_REPAIRED` 在涨、`[DamageAdmission]` 不动 → 写入方在门的外面（§7.3）。
- `raw=0` 但 `health=666` → 账本层正常，raw 层失守（§1.3）。
- `[toaru] ... raw 0.0 -> 0.0` → 已经被写成 0 了，探针只是复读。

---

## 11. 构建 / 部署

```
# agent（两段式：bootstrap stub + agent）
pwsh -File sanctuary-agent\build.ps1         # 依赖硬编码 ASM 路径（C:\Users\24404\...）
pwsh -File supervisor\build.ps1              # 纯 JDK；拷贝目标兄弟模块不存在，会静默跳过

# mod（正式产物；-Ptestbench 才带测试台）
$env:JAVA_HOME='D:\Java\zulu17.58.21-ca-jdk17.0.15-win_x64'
.\gradlew.bat --offline build --console=plain
pwsh -File dev\ship.ps1                      # 游戏在跑时拒绝执行（保护类加载）
```

### 11.1 retransform 该在什么时候做（2026-12-01）

> 一句话：**最好的 retransform 是不需要 retransform**；次好是"每 tick 只做一点点"。

| 优先级 | 时机 | 说明 | 代价 |
|---|---|---|---|
| **1** | `premain`（`-javaagent:sanctuary-agent.jar`） | 类还没加载就装上 transformer，`retransform` 从需求上消失 | 要改启动参数；整合包默认不给 |
| **2** | `ITransformationService`（ModLauncher）/ `ImmediateWindowProvider`（Forge 47.4.11+） | 加载期拿到高优先级转换权，同样不需要补转换 | 要么改 mod 结构，要么 dev 环境发现不了服务 |
| **3** | **运行期 attach + tick 预算补转换**（现在的做法） | `ServerStarted` 排队，每 tick 最多 2 个类，服务器平均 tick > 40ms 就跳过 | 最坏多花几秒，不会卡死 |
| ❌ | `CONFIG_LOAD` / registry / datapack / 资源重载 / 区块加载中 | 转换锁 + ForkJoinPool 都在别人手里，`retransformClasses` 会 parking 等池子 | 实测卡死在 36~37%，一天四次 |

**为什么"一次性批量"也不行**：`retransformClasses` 会让 **Mixin 把该类的所有注入重新跑一遍**，还会触发别家
transformer 的自我保护（例如对 `retransform` 做 burst 检测）。所以数量要小、节奏要散、并且**只补自己需要的类**：

| 需要补的类 | 谁在管 |
|---|---|
| `net.minecraft.world.entity.LivingEntity`（`getHealth/isAlive/isDeadOrDying/setHealth` 方法体替换） | agent 在 attach 时**单个**补（1 个类，实测无卡顿） |
| `SynchedEntityData$DataItem`（直写门） | 首次创建实体时才加载，attach 之后自然经过 transformer，不需要补 |
| `dev.xkmc.modulargolems...GuardedEntity`（宿主权威层） | 目前仍 INACTIVE，等"显式白名单补打"落地 |
| 我们自己的类 | 现在的 tick 队列（数量 ~200，2 个/tick → 约 10 秒内做完） |

**观测**：`deferred retransform queued=N (per-tick=2, budget=40ms)` → 之后每 tick 推进，队列空时
`deferred retransform finished (queued=N)`；期间服务器 tick 超预算会自动暂停，不会把 MSPT 顶上去。

**已知构建坑**
- **绝不能在 `CONFIG_LOAD` 阶段 retransform 已加载类**：`AgentBootstrap.install()` 原来在 `ModConfigEvent` 里立刻
  `retransformLoaded()`（逐类 `retransformClasses`）。2026-12-01 实测：主线程 parking 等 `ForkJoinPool`
  （池子当时在跑资源加载）→ 卡死在 `State transition CONFIG_LOAD running`（36~37%），当天复现 4 次。
  现在：`install()` 只 attach；补偿改到 `armWatch()`（ServerStarted）后 +5s 的后台线程，40 个一批，
  **且只补本模组自己的类**（对整个 `/mods/` 批量重跑所有 Mixin 既慢又会触发别家 transformer）。
- **注入点必须放在"声明该方法的类"上**：`@Inject` 只在 mixin 的 target 类自身找方法，**不往父类回溯**。
  2026-12-01 连续两次启动崩溃就是这条：
  ① `@Mixin(GuardedEntity)` + refmap 写 `L...Entity;m_7307_(...)Z` → `target class ... is not supported`；
  ② 改成无限定 `m_7307_(...)Z` → `could not find any targets ... in GuardedEntity`（方法继承自 Entity）。
  正解：`@Mixin(Entity.class)` + 在 handler 里用 `instanceof`/受保护判定把影响面收窄。
- 同理，refmap 里的 owner 只能等于 mixin 的 target 类，否则按"限定目标"解析并报错。
- `src/main/resources/sanctuary-agent.jar` 是**手工嵌入**的：改了 agent 必须重跑 `sanctuary-agent/build.ps1`
  再复制过来，否则打包进 mod 的还是旧 agent（2026-11-30 就踩过一次）。
- `src/main/resources/sanctuary-agent.jar` 是 2026-11-28 的 334,644 B，本地 `sanctuary-agent/sanctuary-agent.jar`
  是 11-30 的 291,786 B；类清单一致但二进制不同 → **打包进 mod 的可能不是最新 agent**（`native install` 修复就在 11-30）。
  验证方式：解包 mod jar 的 `sanctuary-agent.jar`，看 `NativeLoader.class` 是否调 `install()`。
- `sanctuary-agent.properties` 里 `verbose=true`（与代码默认相反），会让 `patched ...` 刷屏；
  整场战斗排查时才开。
- log 是 append 模式，`sanctuary-agent.log` 混了多轮启动；按 `policy protectOwned=` 切段。

---

## 12. 术语与类清单（速查）

**agent**：`SanctuaryAgent`(入口/线程) · `SanctuaryTransformer`(字节码) · `GuardRuntime`(bootstrap 判据/状态) ·
`Quarantine`(行为标签) · `SelfGuard`(自钉) · `Scrubber`(墓碑清扫) · `TransformerPriority`(链头) ·
`NativeLoader`(native 装载) · `Config`(properties) · `Heartbeat`(未用) · `Rule`(空规则表)

**native**：`sanctuary-win-x86_64.arcane` = `sanctuary_jvmhook.c`（JNI 表桩 + JVMTI 门 + `Agent_OnAttach`）+ `sanctuary_vault.c`（双副本金库）

**mod**：`guard/sanctuary/*`（Sanctuary/RemovalGuard/IndexGuard/IdentityGuard/AttributeGuard/Anchor/Watchdog/
DataGuard/ReadShield/Projection/GuardCanary/DiskShield/ExternalAttacher/ToaruProbe）·
`guard/HealthLedger` + `HealthAuditMath` · `compat/artifact/DamageAdmission` · `mixin/*GuardMixin`

**properties 键**：`protect_owned_golems / global_ban / patch_object_returns / verbose / violations / agent_log`
**系统属性**：`sanctuary.quarantine`(true) · `sanctuary.quarantine.strikes`(1) · `sanctuary.selfpin`(true) ·
`sanctuary.jnitable`(true) · `sanctuary.record.deny`(false)

---

## 13. 明确不承诺的部分（写清楚，省下一轮猜）

1. 同进程内的 native/内核级对手（能改我们自己的判据状态）——现有 native 层只能**发现**，不能阻止。
2. 任何"把写入方搬进原版类"的新 mod：在 P0-2 完成前，一律看不见。
3. 客户端在**独立服务器**（非单机）场景：客户端没有 `Anchor` 表，所有客户端守卫默认 false。
4. `runClient` 依然跑不通（`docs/DEV-RUN.md`），验证方式仍然是"打 jar 进整合包"。

---

## 附录 A：判据并不统一（四个"受保护"口径）

| 口径 | 定义 | 调用者 |
|---|---|---|
| `Sanctuary.protectedGolem` | 非客户端 + `ownerUUID != null`；**刻意不看 mode、不看 `damage_admission.enabled`**（`Sanctuary.java:343-347`） | `Anchor` / `Watchdog` / `Projection` / `AttributeGuard` |
| `DamageAdmission.isProtected` | `DAMAGE_ADMISSION_ENABLED` && `AbstractGolemEntity` && 非客户端 && (`owned_only` ? owner != null : true)（`DamageAdmission.java:72-84`） | **所有写入口的 mixin** |
| `HealthLedger.owned/track` | `owner != null` && `level instanceof ServerLevel`（`HealthLedger.java:802-826`） | 账本 / 修复 |
| `IndexGuard.protectedAlive` | 上一行 + `mode()==ENFORCE` + `!inDeath && !observedDeath`（`IndexGuard.java:273-281`） | 索引/tick 表/直伤门 |

**"活着"的唯一权威 = 账本 `expected > 1.0`**（`LivingEntityAliveReadMixin:61-62`、`RemovalGuard.java:430`、
`Sanctuary.java:114/480`）。raw / `getMaxHealth` / `isDeadOrDying` 全部被判为不可信（`RemovalGuard.java:112-122`）。

**写门放行顺序**（`DamageAdmission.java:193-208`）：
`inLoad|inDeath` → `inInternal` → `isAdmitted(hurt)` → `isHostModWrite`。
`SanctuaryScopes` 的 hurt 是**线程本地栈且要求栈顶实体一致**（`SanctuaryScopes.java:59-70`），
嵌套 hurt 到另一只傀儡时外层不再 admitted。

## 附录 B：已知缺口清单（按代码位置，供下一轮直接改）

1. 直写 `DataItem.value` 无方法可挂（`HealthLedger.java:414-421`，`Config.java:807` 原文承认）。
2. 读侧掩护被硬关：`GuardedEntityHealthReadMixin:61` `if (false)`、`LivingEntityMaxHealthHideMixin:39-42`。
3. `Aegis` 不存在，硬锁实为 `Watchdog`（`Config.java:239/815`、`RemovalGuard.java:364/368/411`）。
4. `RemovalGuard.resurrect`（`:312-358`）无调用者（死代码，被 `hardRepair` 取代）。
5. `writeItemValue` 取了 `f_135348_` 却没 set（`DamageAdmission.java:357-360`）。
6. `Entity#load` 是公开 API，load 作用域直接放行 → `saveWithoutId → putFloat("Health",0) → load` 可写血。
7. `isHostModWrite` 把 `net.minecraft.*` 当可信（`:270-281`）→ 混合进原版类的作者被当原版（§7.2）。
8. 写门只拦"下降"（`:189-191`）；上升/不变一律放行。
9. DataItem 封条只在 join/受击登记（`Sanctuary.java:97`、`:408-430`）→ 没进过世界/没挨打的傀儡不封。
10. `IndexGuard` 在 `reason == null` 时只在 `recentTamper(200)`/`inHurt` 才拦（`:71-75`）→ 先清 reason 再摘索引可绕过。
11. `denyLevelCallback` 两处放行（`:169-176`）。
12. `repairTamper` 只修 `>= max*0.2` 的大幅下降（`HealthLedger.java:606`），慢磨不修。
13. 账本"只采纳向上"（`:303-305`）+ "未准入伤害不记账"（`:114-121`）→ 写门失效时账本也不掉。
14. `expectedOf` 未跟踪时退回 raw（`:337-343`）；首次 `track()` 以 raw 初始化（`:806`）。
15. `AttributeGuard` 只拦 <50% 的腰斩（`AttributeInstanceGuardMixin` / `:65`、`:94`）。
16. SEALED 下关掉三条合法回收路径（`RemovalGuard.java:176-178, 234-236, 270-272`）。
17. 掉落清空只在 SEALED（`Sanctuary.java:143-149`）。
18. `GuardCanary.EXPECTED` 不含 `ga$guardKill/guardRemovalReason/guardOnRemoved/guardPosRaw/alive/deadOrDying/gateValue`（`:27-45`），且类未加载时 `hasHandler` 返回 true（`:99-102`）。
19. `Watchdog.watchIndex` 只盯 overworld 的 `EntityLookup` 对象身份（`:114`）。
20. `DiskShield.lockJars()` 被注释（`:116`）→ 只读锁默认不生效。
21. `/ga guard status` 打的是 `GuardRuntime.statusLine`（黑名单策略），**不是**圣域状态（`GuardCommand.java:233-236`）；圣域状态要看 `/ga guard sanctuary`。
22. `Anchor.statusLine` / `GuardCanary.statusLine` 无任何调用者（死诊断）。

## 附录 C：诊断字段对照（源码 vs jar）

| jar `/diag` 里出现的字段 | 本仓库源码里有对应物吗 | 对应物 |
|---|---|---|
| `agentProtected` | 有 | `AgentBridge.java:72` |
| `liveGolems` | 无字面量 | `Anchor.LIVE.size()` / `watched=` |
| `writeBypass{unexplained}` | 无字面量 | `DamageAdmission.sealedBlocked` + `HealthLedger.outsideAdmission` |
| `rawSync{resync,fail}` | 无字面量 | `DataGuard.healthRestored` |
| `terminalRestore{removal,added,dead,deathTime,bb}` | 无字面量 | `Anchor.recreated` / `RemovalGuard.hardRepair` / `Watchdog.revivedFields` |
| `datawrite{set,assign}` | 无字面量 | `DataGuard.dataChanges`（不是同一口径） |
| `reflectGate` / `vault` / `decoy` / `authority` | 部分 | `DamageAdmission` 反射计数 / `DiskShield.vaultCopies` / `ReadShield`（已关）/ `supervisor` |

> 这张表本身就是 §1.1 的证据：**同一份"实现"在两个地方有不同的计数口径**，说明线上 jar 与仓库源码是两个分支。

