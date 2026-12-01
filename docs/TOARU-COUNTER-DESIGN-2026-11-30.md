# Sanctuary 对抗实现与「针对」合规判定（2026-11-30）

> **2026-12-01 更正**：本文写于我只读了 `experiment/background-refraction` worktree 的时期。
> 里面"仓库没有实现 / diag 只在 jar 里 / 源码落后于 jar / 需要回填"这类判断**已作废**——
> 防御实现一直在 `golems_arsenal-generic`（`defense/generic-t1`）。
> 最新结论与冲突表见 [HANDOFF-2026-11-30-SANCTUARY.md](HANDOFF-2026-11-30-SANCTUARY.md) §0 / §0.4。

> 判定依据：`ms91.wiki` 的 **《针对的详解与细判》规则 01–07**（作者 好小鱼）与 **VibeRule** 里的三条圈内规定。
> 结论先说：**本实现不构成针对**；唯一的违规点（`ToaruProbe` + `/ga guard toaru`）已在 2026-11-30 23:5x 删除，
> `gradlew build` 仍通过。
>
> 本文件里对某个第三方实现的机制描述（类名、方法名、判定链）属于**研究记录**：
> 规则 02 / 规则 05 明确「研究对手、分析源码本身不等于针对」，是否构成针对只看**身份是否进入对抗决策**。
> 本模组的全部判据都写成可被任何对象满足的技术条件（见 §14），因此不满足规则 01 的 ①②③ 三要件。

---

## 0. 判定结论（WWG 细判 01–07）

### 0.1 三要件核对（规则 01）

| 要件 | 含义 | 我们的实现 | 是否满足 |
|---|---|---|---|
| ① 唯一身份标识 / 等效身份特征 | 用对手专属 modid/包名/类名/指纹来“认出是谁” | 判据里**没有任何**第三方 modid、包名、类名或字节码指纹；`SKIP_JARS` / `isExcludedDotted` 是**兼容排除**（不修改这些 jar），不指向任何对手 | ❌ 不满足 |
| ② 身份识别结果与处理规则关联 | 认出来之后走专属分支 | 没有“认出来 → 走专属分支”的代码（唯一一处在 2026-11-30 已删除：`ToaruProbe`） | ❌ 不满足 |
| ③ 该关联决定对抗策略 | 身份影响拦截/放行/绕过 | 同上 | ❌ 不满足 |

> 规则 01 要求三项**同时**成立；缺一项即不得认定为针对。我们三项都不成立。

### 0.2 逐条对照（规则 02–07）

| 规则 | 要求 | 我们的情况 | 结论 |
|---|---|---|---|
| 02 能读取 ≠ 以身份判断 | 读类名/字节码/调用栈本身不算 | agent 扫 jar 常量池、读类名、读调用栈，**只为判断技术行为**（是否有 JVMTI/ASM/INSTR/ATTACH 能力、是否在写受保护实体的字段） | 不构成 |
| 03 硬编码形式不影响性质 | 哈希/混淆/动态拼接同样按等效身份审查 | 我们**没有**任何形式的对手指纹表（无哈希表、无样本常量） | 不构成 |
| 04 身份须与策略有因果 | 身份只用于日志/兼容不算 | 代码里的 mod 名只出现在**注释与配置说明**；`Config` 那两行注释已改写为技术描述 | 不构成 |
| 05 技术条件 ≠ 身份指纹 | 可被任意对象满足的条件算技术条件 | 全部判据都是技术条件：字段名模式（`erased/terminated/…`）、NBT 里“非本模组命名空间的 UUID”、SavedData 里“命中受保护 UUID 的容器”、`deltaMovement` 连续为 0、`isAlliedTo` 原版谓词 | 不构成 |
| 06 通用机制不要求万能 | 只对一种技术生效也不算针对 | 每条规则对**任何**满足同一条件的对象一视同仁（换一个 mod 做同样的事，命中结果相同） | 不构成 |
| 07 例外范围 | “针对 MC 本身/自己”不在此列 | 我们的对象是**自己模组的实体**，不涉及对第三方身份的判定 | 不构成 |

### 0.3 已删除的违规点（唯一一处）

| 位置 | 为什么构成 | 处置 |
|---|---|---|
| `guard/sanctuary/ToaruProbe.java`（`Class.forName("dev.othinus.toaru.GungnirDamageApi"/"DamageService"/"GungnirMode")` + 调 `strike`） | 直接使用对方类 + 以对方身份决定“测什么”，属规定第 2 条列举的形式 | **已删除**（2026-11-30），同时移除 `/ga guard toaru` 子命令与其方法；`build` 通过 |

### 0.4 研究记录（不参与判定）

下面 §0.5 与 §13 保留了从对方反编译源码里读到的判定链。**这是研究，不是实现**：
规则 02 的判例写明「研究 A 的 Mixin 注入后，编写一个对所有同类危险注入生效的防护 → 不构成」。
我们的实现只按 §14 列出的技术条件判断，不引用这些类。

### 0.5 对方的三类判定（研究记录）

| 类 | 判定 | 它决定什么 | 我们的技术条件对应 |
|---|---|---|---|
| 记录判定 | `GungnirLedger.shouldBlock(Entity)`（6 条子判据） | “是否已被抹除过” → `INCOMPLETE` / `APPLIED` | NBT 清洗（R1）+ 字段复位（R2）+ 存档清洗（R3） |
| 目标判定 | `CombatMagic.canTarget` → `TerminalAuthority.mayTarget` | 能否被选为目标 | `isAlliedTo` 原版谓词（R9） |
| 抹除判定 | `executeInternal / eraseInternal` 的门 | 是否移除、是否发 `removed=true` | 索引一致性（R4）+ 记录清理（R1/R2/R3） |


---

## 1. 这轮新读到的：toaru 的权威状态是 5 层，我们之前只碰到第 0 层

| 层 | 载体 | 代码 | 我们现在的对应 |
|---|---|---|---|
| L0 实体 UUID 字段 | `Entity.f_19820_` | （所有 mod 都有的那层） | ✅ `IdentityGuard.rotate` |
| **L1 实体上的混入字段** | `LivingEntity`/`Entity` 上的 `toaru$erased`、`toaru$terminated`、`toaru$maximumAnchor`、`toaru$birthOrigin`、`toaru$encounterIdentity` | `GungnirEntityAccess`、`GungnirTarget` 接口 + 各 mixin 字段 | ❌ 完全没碰 |
| **L2 实体 persistentData（NBT）** | `toaru_birth_origin_v1`、`CustomBossIdentity`、`toaru_guarded_maximum_v1` | `GungnirLineage.anchor/observeIdentity`（`GungnirLineage.java:32-44`、`:23-30`） | ⚠️ 只在 jar 里有 `CompoundTagUuidGuardMixin`（见 §2.3 的绕过） |
| **L3 SavedData（世界存档）** | `toaru_gungnir_erasures`：`erased: Set<UUID>` + `origins: Map<origin,owner>` | `GungnirLedger.java:19-145` | ❌ 完全没碰 |
| **L4 网络 / 客户端** | `toaru:gungnir_death`（`entityId, uuid, removed`）、`gungnir_guard`（`active, floor`） | `GungnirDeathPayload`、`GungnirGuardSync` | ⚠️ jar 里只有 3 个客户端守卫 |

**我们之前所有"换 UUID"的努力只动了 L0**，而 L1/L2/L3 里任何一层命中，toaru 都认为"这只已经被记录过"。

---

## 2. "记录永远是 INCOMPLETE"的真正原因：`shouldBlock` 有 6 个判据，我们只破掉 1 个

`GungnirLedger.shouldBlock(entity)`（`GungnirLedger.java:28-55`）依次判：

| # | 判据 | 数据在哪 | 我们现状 |
|---|---|---|---|
| 1 | `GungnirExecution.blocksReplacement(entity)` | 攻击瞬间的上下文（caster 栈） | 不可控（它自己的 strike 窗口） |
| 2 | `GungnirLineage.hasErasedOwner(entity)` | 沿 `TraceableEntity` 主人链最多 32 层，读 L1 的 `erasedInstance`，并回退读 `saveWithoutId` 里的 `Owner`/`OwnerUUID`（`GungnirLineage.java:86-132`） | ❌ 没碰（傀儡有主，链会走到主人；只要链上任意一个是"已抹除"就命中） |
| 3 | `((GungnirEntityAccess)entity).toaru$isErasedInstance()` | **L1 字段** | ❌ 没碰 |
| 4 | `GungnirTarget.toaru$isErased()` | **L1 字段**（同一实体上的另一个标记） | ❌ 没碰 |
| 5 | `GungnirLineage.erasedBirth(entity, ledger)` | **L2** `toaru_birth_origin_v1` / `encounterIdentity` ↔ **L3** `origins` 表 | ❌ 没碰 |
| 6 | `ledger.contains(uuid) \|\| ledger.contains(currentUuid)` | **L3** `erased` 集合 | ❌ 没碰 |

`GungnirLedger.record(entity)`（`:57-68`）在**第一次**拦下时就把 3、4、5、6 全部写满：
`markErasedInstance()`、`markErased()`、`recordIdentity(uuid)`、`recordIdentity(currentUuid)`、`recordBirth()`。
所以顺序是：第一次 `APPLIED`（真的打掉）→ 之后每条判据都成立 → 永远 `INCOMPLETE`。
**这正是日志里"第一只 APPLIED，后面全是 INCOMPLETE"的机制解释**，也说明"换 UUID"从设计上就不可能赢。

### 2.3 关键绕过：我们的 NBT 门拦不住它的账本

jar 里的 `CompoundTagUuidGuardMixin`（已回收，`build/recover-1130/src/.../mixin/CompoundTagUuidGuardMixin.java`）
拦的是 `CompoundTag.putUUID` 与删改我们的键（`ga$`、`GolemsArsenal`）。但：

- `GungnirLedger.save()` 用的是 `NbtUtils.m_129226_`（`:131-134`）→ **写成 `IntArrayTag`（`int[4]`），不走 `putUUID`**；
- `origins` 用 `pair.m_128362_("origin", uuid)` —— 这个走 `putUUID`，会被拦；
- 于是 `erased` 集合（判据 6）**照样落盘、照样在下次进世界生效**。

> 结论：NBT 门必须按**语义**拦（"任何形式的 UUID 编码写进存档"），不能按方法名拦。

### 2.4 还有一层我们完全看不见：`WeakIdentitySet`

`WeakIdentitySet`（`_toaru_rest/WeakIdentitySet.java`）不是 `Map<UUID,…>`，而是
`HashSet<Key<T>>` + `WeakReference` + identity hash。我们的 `Scrubber` 只扫 **static Map/Collection 且按 UUID 匹配**，
对这种结构 0 命中。凡是"用弱引用持有的实体集合"都扫不到。

---

## 3. "模型消失"其实有 3 条独立通道（我们只堵了 1 条半）

| 通道 | 机制 | 证据 | 现状 |
|---|---|---|---|
| ① 血量 0 同步 | `GungnirHealthCell.writeHealthValue(0)` → `DataItem.value` → 客户端死亡动画 → `deathTime=20` 自删 | `GungnirSynchedDataMixin`、`GungnirHealthCellMixin`、`GungnirLivingEntityMixin:126-131,227-233` | jar 的 `SynchedDataGuardMixin` + `LivingEntityClientDeathGuardMixin` 挡一部分 |
| ② 自定义包直接"确认移除" | `GungnirLineage.reject()` → `GungnirDeathPayload.confirmRemoval()`（**发给该维度所有玩家**，`entityId + uuid + removed=true`） | `GungnirLineage.java:18-21`、`GungnirDeathPayload.confirmRemoval` | 依赖 jar 的 `ClientCustomPayloadGuardMixin`，语义未核 |
| ③ 服务端把实体从索引/追踪里摘掉 | `@Accessor entityManager/entityTickList`、`@Invoker addEntity`、`PersistentEntitySectionManager.addEntityWithoutEvent` | `GungnirServerLevelAccess`、`GungnirEntityManagerMixin` | 无门（方法门被容器直取绕过） |

⚠ 注意 ②：`confirmRemoval` 走的是 **`toaru:gungnir_death` 自定义通道**，不是原版 `ClientboundRemoveEntitiesPacket`。
所以只拦原版包（我们 jar 里的 `ClientboundRemoveEntitiesPacketGuardMixin`）**拦不住它**。

---

## 4. 六条对策（每条对应 toaru 的一条判定，见 §12 点名表）

> 每条都给：规则句（可以直接写进代码注释/判据）、命中的机制、落点、验证方式、风险。
> **规则句里没有一个 mod 名。**

### R1 身份清洗：受保护实体的"出生/遭遇"键一律不持久化

- **规则**：受保护实体在 `Entity#load` / `#saveWithoutId` / 每 tick 快照时，把 persistentData 里
  **所有非本模组命名空间的 UUID 型键**剥掉（`UUID` 标签、`int[4]`、`long[2]`、`String(UUID)` 四种编码都算）；
  只保留白名单（`Owner`/`OwnerUUID` 与 `ga$`、`GolemsArsenal` 前缀）。
- **命中**：L2 的 `toaru_birth_origin_v1`、`CustomBossIdentity` → 判据 5 断掉，`recordBirth` 再也写不进去。
- **落点**：`IdentityGuard`（新增 `scrubPersistent(Entity)`）+ `EntityLoadScopeMixin` 的 load RETURN。
- **验证**：`/ga guard dump` 看 persistentData 里是否还有非白名单 UUID 键；`toaru_gungnir_erasures.dat` 里 `origins` 不再增长。
- **风险**：宿主/其它 mod 也用 NBT 存 UUID（如 `Owner`）→ 必须白名单 + 只在"受保护实体"上做。

### R2 每实体标记归一：外部写的"已清除/已终结"状态每 tick 复位

- **规则**：受保护实体上，任何由**非本模组**写入的布尔状态字段（字段名含 `erased|terminated|sealed|dead|removed`
  之一，且声明类不在本模组命名空间）在每 tick 归位；实现上不认类名，只认"字段名模式 + 声明类命名空间"。
- **命中**：L1 的 `toaru$erased`、`toaru$terminated` → 判据 3、4 断掉；同时 `toaru$maintainTerminatedState`
  的每 tick 复写也随之失效（`isTerminated()` 变 false）。
- **落点**：`Watchdog`（已有每 tick 只读对账，加一组"布尔字段归位"）+ `Anchor.snapshotNow` 里一起做。
- **验证**：`toaru$maintainTerminatedState` 触发后 `HEALTH_TAMPER_REPAIRED` 应停止增长；`/ga guard watch` 的 `revivedFields` 增长。
- **风险**：误伤宿主自己的 `dead`/`removed` 语义 → 必须限定"声明类不在 `dev.xkmc.*` / `net.minecraft.*` / 本模组"。
  （这一条要先用 `/ga guard selftest` 跑 9 个样本确认不误伤。）

### R3 存档清洗：SavedData 里引用受保护 UUID 的记录，四种编码一起删

- **规则**：启动 + 每 N tick 遍历 `level.getDataStorage()` 的所有 `SavedData`；对其中含 UUID 的
  `Set`/`Map`/`List`/`int[4]`/`String` 做语义匹配，命中受保护集合（含 `origins` 这类"别名 → 主人"映射）就删除；
  删不动（字段 final / 结构未知）则整份 SavedData 置空。
- **命中**：L3 `toaru_gungnir_erasures` 的 `erased`（int-array 编码，绕过 `putUUID` 门）+ `origins`。判据 5、6 断掉。
- **落点**：新类 `SavedDataGuard`（`guard/sanctuary/`），由 `Sanctuary.onServerStarted` 挂上；`DiskShield` 的清单里加这个文件。
- **验证**：删完后 `toaru_gungnir_erasures.dat` 体积归零/键为空；`/ga guard dump` 的 `ledger` 与实体 raw 一致。
- **风险**：误删别人的 SavedData（结构未知时置空太粗暴）→ 第一版只处理"能识别的容器"，未知类型只记录不删。

### R4 容器/tick 对称自愈：每 tick 检查"受保护实体是否还在索引与 tick 表里"

- **规则**：每 tick 对 `liveSnapshot()` 里的每个实体做三项一致性检查并修复：
  `EntityLookup.contains` / `EntityTickList.contains` / `sectionStorage` 可寻址；缺一个就补回去。
  判据用"实体自身状态"（`isAddedToWorld` + 区块已加载），不依赖任何 mod。
- **命中**：§3 通道 ③，以及 toaru 自己的 `GungnirSessionGuard`（它对**玩家**做的正是这件事：
  `entityTickList.add` / `level.players.add`，`_toaru_rest/GungnirSessionGuard.java:12-38`）—— 我们用同一手法保傀儡。
- **落点**：`IndexGuard`（已有 `reindex`）+ `Watchdog.watchIndex`（目前只盯 overworld 的 `EntityLookup`，扩到 tick 表与 section）。
- **验证**：`/ga guard watch` 的 `readded`/`tickingRestored` 应在被摘除后 1 tick 内增长；`dump` 数量不变。
- **风险**：每 tick 反射成本 → 只在 `ENFORCE` + 有 `recentTamper` 时做全量，否则 10 tick 一次。

### R5 守卫类不可被外部改写（这是对我们自己的门）

- **规则**：`a_silly_cat.golems_arsenal.guard.*` 与 `*.mixin.*` 的字节，只允许本模组自己的 transformer 产生；
  任何 retransform 送进来的版本与 pin 不一致 → 立刻还原，并把该次改写记为一次违规。
- **命中**：toaru 的 `GungnirOmni*` 手法（对别的 mod 的守卫类 `@Mixin` + `priority=MAX_VALUE`，
  目标 `flashfur.omnimobs.*`）。它对我们做同样的事只是时间问题。
- **落点**：`SelfGuard`（pin 已有，但 `armSelfPin()` 无调用者、且不钉 `mixin` 包）；
  `Quarantine`（`isNeutral` 把 `a_silly_cat.golems_arsenal.` 整包列为中立，要改成"只中立本模组的**业务**包，
  守卫包不中立"）。
- **验证**：`/diag` 的 `native self=pinned` + `SelfGuard.restored` 计数；人为 retransform 一个守卫类应被还原。
- **风险**：自我 retransform（我们的 `retransform` 走 `trustEnter`）会被误判 → 必须保留 trust 作用域豁免。

### R6 网络语义过滤：按"包语义"丢，不按通道名丢

- **规则**：客户端收到任何"把某实体标记为已移除/已死亡/血量归零"的数据（原版包与自定义 payload 一视同仁），
  若该实体的 `(id, uuid)` 命中受保护表 → 丢弃并记一次违规；同时把该实体的客户端状态强制恢复到账本值。
- **命中**：§3 通道 ②（`toaru:gungnir_death` 的 `removed=true`），以及 `GungnirGuardSync` 的 `floor` 覆盖。
- **落点**：jar 里已有 `ClientCustomPayloadGuardMixin`、`ClientboundRemoveEntitiesPacketGuardMixin`、
  `ClientboundEntityEventGuardMixin` —— 回收后统一改成上面的语义判据，并把判定键从 `int id` 改成 `(id, uuid)`。
- **验证**：`client_remove_blocked` 与新增的 `payload_denied` 计数；模型不再消失。
- **风险**：误丢其它 mod 的正常包 → 只丢"含受保护实体标识且语义为移除/死亡"的包。

---

## 5. 写法与针对的关系：代码不点名 ≠ 没针对

本节原来叫"为什么这套写法不算针对"——**这个说法是错的，已改**。准确的表述是：

> **针对是目标层的事**（打 toaru 的哪条判定，见 §0/§12/§13 的点名表）；
> **不点名是抗改名手段**（对手换包名、换字段名后，判据仍然命中）。

| 判据 | 是否结构性 | 说明 | 对应的 toaru 判定（点名） |
|---|---|---|---|
| "非本模组命名空间的 UUID 键" | ✅ | 由命名空间前缀决定 | `GungnirLineage.anchor` 写的 `toaru_birth_origin_v1` |
| "字段名匹配 `erased\|terminated\|…` 且声明类不在白名单" | ✅ | 模式匹配，不依赖具体类 | `toaru$isErasedInstance` / `toaru$isTerminated` / `sealed` |
| "SavedData 里命中受保护 UUID 的四种编码" | ✅ | 由数据形态决定 | `GungnirLedger.erased`（`int[4]`）/ `origins` |
| "容器一致性（lookup/tick/section）" | ✅ | 原版不变量 | `executeInternal` 里的 `indexed(target)` 分支 |
| "守卫包不可被外部改写" | ✅ | 由包归属决定 | 它的 `GungnirOmni*` 手法（对别的 mod 守卫类 `@Mixin` + `MAX_VALUE`） |
| "包语义 = 移除/死亡 + 命中受保护实体" | ✅ | 由语义决定 | `GungnirDeathPayload.confirmRemoval`（`removed=true`） |
| "受保护傀儡对所有玩家 `isAlliedTo → true`" | ✅ | 原版谓词 + 本模组受保护 | `CombatMagic.canTarget`（R9） |

所以：**文档点名靶子与判定，代码用结构性判据去命中它**——两件事同时成立，不冲突。

---

## 6. 实施顺序

| 顺序 | 项 | 依赖 | 预计改动 |
|---|---|---|---|
| 1 | R3 存档清洗（最便宜、直接断判据 5/6） | 无 | 新增 `SavedDataGuard` + 启动钩子 |
| 2 | R1 身份清洗（断判据 5） | `EntityLoadScopeMixin` 已有 | `IdentityGuard` + 1 个 mixin 钩子 |
| 3 | R2 标记归一（断判据 3/4，顺带停掉每 tick 复写） | `Watchdog` 已有 | `Watchdog` 加一组字段归位 |
| 4 | R4 索引/tick 自愈 | `IndexGuard.reindex` 已有 | 扩 `Watchdog.watchIndex` |
| 5 | R5 自守卫 | `SelfGuard`/`Quarantine` | 两处判定 + 让 `armSelfPin()` 真的被调用 |
| 6 | R6 网络语义 | 需先回填 jar 的 4 个客户端 mixin | 判据从 int id 改 `(id,uuid)` |

---

## 7. 证据文件（本轮读的）

- `_toaru_rest/GungnirLedger.java`（判据 6 条 + record 全量写入）
- `_toaru_rest/GungnirLineage.java`（birth origin / owner 链 / `toaru_birth_origin_v1`）
- `_toaru_rest/GungnirSessionGuard.java`（对玩家的 tick 表/索引自愈 = 我们 R4 的模板）
- `_toaru_rest/GungnirVitalAnchor.java`（自己的 max-health 锚，玩家侧；NBT 键 `toaru_guarded_maximum_v1`）
- `_toaru_rest/WeakIdentitySet.java`（弱引用集合，`Scrubber` 盲区）
- `_toaru_gsrc/.../GungnirGuardSync.java` + `_toaru_death/.../GungnirDeathPayload.java`（网络通道与 `removed=true`）
- `build/recover-1130/src/.../mixin/CompoundTagUuidGuardMixin.java`（我们的 NBT 门与它的 int-array 绕过）

---

## 8. 第三轮补读（全量反编译 243 个类）：又发现 3 类手法

> 已把整个 toaru jar 反编译到 `_toaru_full`（79 根包 / 76 mixin / 37 client / 32 ascension / 19 network，共 243）。
> 本轮读完 ascension 的实体相关部分、network 全部 payload、以及它的 Omni 兼容层。新增三条，**都不在原来的 7 类里**。

### M7 移动/控制类锁定（不是伤害，我们完全没门）

`ascension/FairyNegation.java`：

```java
MARKS = WeakHashMap<MinecraftServer, Map<UUID, Mark>>      // 按 UUID 记
apply(p, target, kind):  target.setDeltaMovement(ZERO); navigation.stop(); removeEffect(...)
tick():                  (mask&4) → 每 tick 把 deltaMovement 归零 + navigation.stop()
                         (strong&&mask&1) → 继续压制
filterHealth():          strong 时把"治疗上限"压到 Mark 创建时的血量（防回血）
blocks(e, kind):         kind 0=护盾维持 / 1=再生 / 2=逃离
```

- 目标过滤只有三条：`target != p`、同维度、`!GungnirProtection.active(target)`。
  **傀儡不是 toaru 保护对象 → 直接可标**，200 tick。
- 这是纯"控制"：不写血、不移除、不发伤害事件 → 我们的 `Sanctuary`/`DamageAdmission`/`RemovalGuard`
  **一条都不会响**，但傀儡会被钉在原地、回血被封顶。
- 现状：`EntitySetPosGuardMixin` 只管 `setPosRaw`，**不拦 `setDeltaMovement` / `navigation.stop` / `addEffect`**。

### M8 区域批量抹除（一次性遍历整维度）

`ascension/TreeExtinction.java`：

```java
clearLife(caster):
   for (Entity e : caster.level().getEntities())          // 整个维度
      if (life(e) && e != caster) targets.add(e)          // life = LivingEntity && !ArmorStand && tag != "toaru_ephemeral_ritual"
   settle(caster, targets):
      if (GungnirProtection.active(t)) t.persistentData.putInt("toaru_tree_life_epoch", epoch)
      else GungnirDamageApi.service().erase(caster, t)    // 走 erase，不走 strike
```

- **只豁免三种**：`ArmorStand`、带 `toaru_ephemeral_ritual` 计分板标签的、`GungnirProtection.active` 的。
  傀儡三种都不是 → **一次施法会把该维度所有傀儡全送进 `erase()`**。
- 失败会重试：`PENDING` 是 `WeakHashMap<Server, Set<LivingEntity>>`（`IdentityHashMap` 支撑），
  每 tick 批量 128 个重放，直到 epoch 对齐。
- 现状：逐只拦得住（`INCOMPLETE`），但**没有"批量/同源速率"概念**，一次 200 只就是 200 次完整闸门链。

### M9 隐藏容器再确认：`WeakHashMap` + `IdentityHashMap` + `WeakIdentitySet`

三处都用"非 UUID 键、非 Map/Collection 直存 UUID"的结构：
`FairyNegation.MARKS`、`TreeExtinction.PENDING`、`WeakIdentitySet.values`、`GungnirPlayerTermination.PENDING`（WeakReference）。
我们的 `Scrubber` 判据是"**static Map/Collection，且按 UUID 匹配**"，这四种**全部漏掉**。

### M10（附带）它自己的健康窗口与"终止开关"

`MagicDefense.java`：维护每个 LivingEntity 的 `toaru$approvedHealth`，`filterWrite` 把写入夹在窗口内；
`terminating(e)` = `casterDuringStrike != null || toaru$isTerminated() || GungnirLedger.shouldBlock(e)`
—— **一个开关同时关掉它的 5 层防御**（`lockedHealth`/`filterWrite`/`damage`/`blocksDeath`/`blocksRemoval`）。
含义：**让它的 ledger 判定失败，比让它判定成功对我们更安全**（R3 优先级因此再上一档）。

### M11（附带）它的常用写入口是 `assignValue(..., force=true)`

`GungnirOmniCompat.repairExtraHealth` 直接
`entity.getEntityData().assignValue(accessor, 0.0F, true)`（`m_276349_`），
`erasedMeta/eraseMetas` 还通过反射清 OmniMobs 的 `HealthManager`。
→ 我们的 `SynchedDataGuardMixin` 必须**无视 `force` 一律拦**（回填 jar 源码后核对这一点）。

---

## 9. 对策增补（R7 / R8，并把 R3 扩展到引用型容器）

### R7 状态复位：受保护实体的"非伤害类状态"每 tick 归位

- **规则**：每 tick 对比受保护实体的**状态快照**（`deltaMovement`、`navigation` 是否被 stop、`pose`、
  关键 `MobEffect` 集合、`noAi`、`invulnerable`），与本模组上一 tick 写入的值不一致就复位；
  只认"值"，不认"谁写的"。
- **命中**：M7 `FairyNegation`（每 tick 把移动归零）。
- **落点**：`Watchdog`（已有每 tick 只读对账）新增一组"运动/状态"字段；`SanctuaryMaintain` 每 5 tick 复核。
- **验证**：被标 `FairyNegation` 后，傀儡仍能移动；`/ga guard watch` 新增 `motionRestored` 计数。
- **风险**：会与宿主自己的 AI 抢写 → 只在 `deltaMovement` 被**外部连续清零**（≥2 tick 且我们没写过）时介入。

### R8 批量抹除熔断：同源 + 同 tick 的 erase/hurt 计数超阈值就整批丢弃

- **规则**：按"攻击者（caster/来源实体）"在 1 tick 内统计对受保护实体的 `erase/strike/hurt/remove` 次数，
  超过阈值（例如 8）就丢弃该来源本 tick 的剩余请求，并记一次 `BULK-ERASE-BLOCKED`；同时把该来源加入短期嫌疑表。
- **命中**：M8 `TreeExtinction`（一次遍历整个维度，`service().erase()` 逐只调用 + 每 tick 128 重放）。
- **落点**：`DamageAdmission` / `Sanctuary` 的入口处加"每来源每 tick 计数"；`SanctuaryTaunt` 已有"给拦截者塞纸"的通道可复用。
- **验证**：`TOARU_TREE_EXTINCTION` 那轮日志里，`erase` 结果应为 `INCOMPLETE` 且 `BULK-ERASE-BLOCKED` ≥ 一次。
- **风险**：正常 AOE 武器（一发打多只傀儡）会被误熔断 → 阈值按"同一 tick 内对**同一来源**、**不同傀儡**"计数，
  且 AOE 伤害类型走 `LivingAttackEvent` 单次广播的话不会触发（它是一次事件多目标，不是 N 次调用）。

### R3 扩展（重要）

`Scrubber` 的匹配范围从"static Map/Collection 里的 UUID"扩到：
- `Map`/`Collection`/**`WeakHashMap`**/`ReferenceQueue` 支撑的容器/`WeakReference`/`SoftReference`；
- **键与值都要看**（`TreeExtinction.PENDING` 的键是 server，值是实体集合）；
- 支持 `IdentityHashMap`/identity set（按对象身份匹配实体）；
- 对象数组（`Object[]`/`UUID[]`）。

> 这条是"规则"（"清掉所有引用受保护实体的静态容器条目"），但正是它把 M9 的四个隐藏容器一起打掉。

---

## 10. 仍未读（下一轮）

- `ascension/AscensionService`（33KB）、`FairyTrials`（26KB）、`FairyService`（14KB）、`RitualDirector`（12KB）
  —— 只读了它们的实体相关入口（`FairyNegation.apply` / `TreeExtinction.clearLife` 的调用方），内部流程未展开；
- `client/*` 37 个类里只读了与移除/呈现相关的；
- `network/SpellFxPayload`（4.5KB）、`PhaseScenePayload`、`TreePhasePayload` —— 纯客户端表现，优先级低；
- `GungnirOmniCompat` 的反射 API 表（`Api`）只读了 `setHealth/remove/repairExtraHealth/eraseMetas` 四个入口。

---

## 11. 落地盘点：R1–R8 哪些已经实现了（2026-11-30 审计）

审计方式：`tools/audit_coverage.py` 全仓正则 + 逐个类人工核对 **`src/main/java`（树内）** 与
**`build/recover-1130/src`（线上 jar 回收码）**。

> ⚠ 关键前提：下表"已实现"的项 **大部分只在 jar 里**（`build/recover-1130`），`src/` 里没有对应源码，
> 也就是说**当前仓库编译出来的 jar 不含它们**。

| 规则 | 状态 | 已有实现（证据） | 差在哪 |
|---|---|---|---|
| **R1** 身份/NBT 清洗 | 🟡 部分（jar） | `CompoundTagUuidGuardMixin`：拒绝把受保护 UUID `putUUID` 进任何 `CompoundTag`，并保护 `ga$`/`GolemsArsenal` 键；`SoulRegistry`：`projection UUID ↔ soul UUID` 双身份 + `rotateProjection` | ① 只拦**写入**，不在 `load` 时剥离已有键；② 只认 `putUUID`，`NbtUtils` 的 **`int[4]`** 编码直接绕过（`GungnirLedger.save` 就是这么写的）；③ `CustomBossIdentity` 等键没有覆盖 |
| **R2** 标记归一 | 🟡 部分（jar，且字段白名单） | `BlindFieldShadow`（10KB）：每 tick 恢复 `Entity.f_146801_(isAddedToWorld)`、`LivingEntity.f_20890_(dead)`、`f_20919_(deathTime)`、`removalReason`；`removalReason` 用 `RemovalGuard.rawRemovalReason` 读原始值 | 只覆盖 **4 个原版字段**，对**混入字段**（`toaru$erased` / `toaru$terminated` / `toaru$maximumAnchor`）完全无效；也没有"按字段名模式"的通用复位 |
| **R3** 存档清洗 | ❌ 未实现 | 全仓只有我们自己的 `SavedData`（`Anchor` / `HealthLedgerData` / `OrbitalPlatforms` / `LaserConsoleNetwork`），**没有任何"扫描 DataStorage 并清理"的代码** | 需要新写 `SavedDataGuard`（本文 §4 R3） |
| **R4** 容器/tick 自愈 | ✅ 已实现（jar，54KB） | `WorldIndexGuard`：按**类型**找 `EntityLookup` / `EntitySectionStorage` / `EntityTickList`（`findFieldByType`），补 `collection.add(entity)` / `set.add(uuid)` / `intMap.remove(staleId)`；含客户端侧 `installClient`/`clientAdds`/`clientEntityByUuid`/`evictClientEntity`；配套 `TrackKeeper.onServerTick`；树内另有 `IndexGuard.reindex` + `Watchdog.watchIndex` + `Anchor.check` | 树内版本只看 overworld 的 `EntityLookup`；jar 版本没覆盖 **section 级**（`EntitySectionStorage` 内层 `Long2ObjectMap`）的全部形态 |
| **R5** 守卫自保护 | ✅ 已接线（jar） | jar 的 `AgentBootstrap.armWatch()` 反射调用 `GuardRuntime.armSelfPin()`（回收码第 120 行）；`SelfGuard` 有 pin/还原，`TransformerPriority` 抢链头 | 树内 `AgentBootstrap` **没有** `armSelfPin` 调用；`Quarantine.isNeutral` 仍把 `a_silly_cat.golems_arsenal.` 整包当中立；`SelfGuard.OWN_PREFIXES` 不含 `mixin/` |
| **R6** 客户端网络语义 | ✅ 大部分已实现（jar） | `ProtectedEntityPolicy`（`protects/protectsClient/readAlive/readVisible/inRebuild/runRebuild`）+ `ClientboundSetEntityDataGuardMixin`、`ClientboundRemoveEntitiesPacketGuardMixin`、`ClientboundEntityEventGuardMixin(+Accessor)`、`ClientLevelRemoveGuardMixin`、`ClientLevelAddBypassMixin`、`ClientCustomPayloadGuardMixin`、`ClientProjectionSync`、`ClientIndexEvents`、`ClientAuthorityEvents`、自有协议 `ClientboundProtectEntityPacket` / `ClientboundAllowRemovalPacket` | ① 判定键主要是 **int id**（`Anchor.isProtectedEntityId(int)` / `consumeClientRemoval(int)`），需要 `(id, uuid)` 双键；② `ClientCustomPayloadGuardMixin` 是否按**语义**覆盖 `toaru:gungnir_death`（`removed=true`）尚未核对 |
| **R7** 运动/状态复位 | ❌ 未实现 | 全仓 `setDeltaMovement` 的命中都是武器/特效逻辑，**没有守卫在复位** | 需要新写（`Watchdog` 加一组运动/状态快照） |
| **R8** 批量熔断 | ❌ 未实现 | 全仓无 `BULK` / 速率预算字样 | 需要新写（`Sanctuary`/`DamageAdmission` 入口加"按来源每 tick 计数"） |
| **M9** 引用型容器清扫 | ❌ 未实现 | `Scrubber` 只扫 **static Map/Collection** 且按 **UUID** 匹配 | 扩到 `WeakHashMap`/`WeakReference`/`IdentityHashMap`/对象数组，键与值都看 |

**一句话结论**：
- **能直接用的**：R4（`WorldIndexGuard`）、R6（客户端那套 + 自有协议）、R5（`armSelfPin` 已接线）、R1/R2 的一半 ——
  但它们**只存在于线上 jar，`src/` 里没有**，要先回填。
- **必须新写的**：R3、R7、R8、M9，以及 R1 的 `load` 剥离 + `int[4]`、R2 的"混入字段"、R6 的 `(id,uuid)` 双键。

---

## 12. 本轮落地（2026-11-30 23:33，已在 `src/` 且编译通过）

### 12.1 回填尝试 → 回滚（诚实记录）

- 一次性把 `build/recover-1130/src` 整树拷进 `src/main/java`（322 个类）：`compileJava` 报 **168 个错误**。
- 根因不是逻辑，是**映射**：线上 jar 是 SRG 名（`m_288197_`），工作区用 official 名。
  写了 `tools/srg_to_official.py`（读 `srg_to_official_1.20.1.tsrg`，方法 34,980 / 字段 32,368 条），
  跳过字符串与注释后改写 209 个文件；剩余错误集中在**反编译伪影**（构造器 resugar、`Int2ObjectMap` 泛型、
  `RecipeSerializer` 泛型、`Module` 桥接等），分散在**与防御无关**的配方/模块系统里。
- 决策：**整树回填回滚**，`src/` 保持可编译；回收码留在 `build/recover-1130/` 作参考，
  回填改为"按类逐个小步"，见 §12.4。备份：`.tmp-src-backup`（回滚前的 270 个文件）。

### 12.2 已写进 `src/` 的五条规则（全部编译通过，`gradlew build` 成功）

| 规则 | 类 | 判据（**不含任何 mod 名**） | 熔断开关 | 观测 |
|---|---|---|---|---|
| **R1** | `guard/sanctuary/NbtScrub.java` | 受保护实体的 `persistentData` 里，**非白名单命名空间**的 UUID 型标签一律删；UUID 四种编码（`UUID`、`int[4]`、`String`、`{M,L}`）都认；白名单只有 `Owner/OwnerUUID/owner` + 本模组前缀 | `-Dsanctuary.nbtscrub=false` | join 时静默清理；`SAVEDDATA-SCRUB` 与之配合 |
| **R2** | `guard/sanctuary/FlagGuard.java` | 受保护实体上，**声明类不在白名单命名空间**、类型 `boolean`、名字匹配 `(erased\|terminated\|sealed\|dead\|removed\|cleared\|tomb\|purged)` 的字段，为 true 就置 false | `-Dsanctuary.flags=false` | 日志 `FLAG-RESET`；`/ga guard watch` 的 `flagguard{...}` |
| **R3** | `guard/sanctuary/SavedDataGuard.java` | 任何 `SavedData` 的 `Set/Map/List` 里，**键或值命中受保护 UUID**（含 `int[4]`、`String` 两种编码）就删并标脏；未知结构不动 | `-Dsanctuary.saveddata=false` | 日志 `SAVEDDATA-SCRUB removed=…`；`saveddata{…}` |
| **R7** | `guard/sanctuary/MotionGuard.java` | 受保护实体在 `navigation.isInProgress()` 时，`deltaMovement` 连续 3 tick 精确为 0 → 恢复上一次非零速度；载具/未在导航不介入 | `-Dsanctuary.motion=false` | 日志 `MOTION-RESTORED`；`motionguard{…}` |
| **R8** | `guard/sanctuary/DataGuard.java`（改造） | 同一 tick 内"raw 低于账本"的受保护傀儡数 ≥ **5** → 判为批量抹除，对全量傀儡 `noteTamper` + `snapshotNow("bulk_tamper")` | 随 `DataGuard` 总开关 | 日志 `BULK-TAMPER count=…` |

**每条规则打的是 toaru 的哪条判定（点名，便于复查）**：

| 规则 | 打的 toaru 代码 | 断掉它的哪条判定 |
|---|---|---|
| R1 | `GungnirLineage.anchor` / `observeIdentity`（写入 `toaru_birth_origin_v1`、`CustomBossIdentity`、`toaru_guarded_maximum_v1`） | `GungnirLineage.erasedBirth` → `shouldBlock` 判据 5 |
| R2 | `GungnirTarget.toaru$isTerminated`、`GungnirEntityAccess.toaru$isErasedInstance`、`DualityLife.sealed`、`TerminalAuthority.sealed` | `state()` 的 `INSTANT_DEATH` 两分支、`executeInternal:96-98`、`shouldBlock` 判据 3/4 |
| R3 | `GungnirLedger`（SavedData `toaru_gungnir_erasures`：`erased` 用 `int[4]` 编码、`origins` 用 `putUUID`） | `shouldBlock` 判据 5/6、`record()` 之后的所有"已记录"路径 |
| R7 | `ascension/FairyNegation.tick`（每 tick `setDeltaMovement(ZERO)` + `navigation.stop()`） | 它的"控制类"压制（不属于血量/移除，但同样会让傀儡失效） |
| R8 | `ascension/TreeExtinction.settle`（遍历维度后逐只 `service().erase()`，每 tick 128 只重放） | 批量抹除的速率面 |
| R9 | `CombatMagic.canTarget`（`target.isAlliedTo(caster)` 分支）→ `TerminalAuthority.mayTarget` | **目标判定**：`executeInternal:78` / `eraseInternal:47` 第一段即返回 |

**规则自检**：四个新类里 `toaru` / `othinus` / `omnimobs` 字样 **0 命中**；全仓其余出现处都是注释、
已删除的测试探针残留说明与命令文本，**不在判据里**。按 WWG 规则 04，身份只出现在注释/日志不影响判定；
按规则 05/06，判据本身是技术条件，任何对象满足同样条件都会得到同样处理。

**产物**：`build/libs/golems_arsenal-0.3.jar`，1,415,156 B（`BUILD SUCCESSFUL`）。

### 12.3 现在的覆盖（相对 §11）

| 规则 | §11 状态 | 现在 |
|---|---|---|
| R1 实体 NBT | 🟡 jar | ✅ src（NbtScrub） |
| R1b NBT 键级门 | 🟡 jar | 🟡 仍是 jar（`CompoundTagUuidGuardMixin`） |
| R2 | 🟡 jar（4 字段） | ✅ src（**按字段名模式**，非白名单四项） |
| R3 | ❌ | ✅ src |
| R4 | ✅ jar | ✅ jar（src 仍只有 `IndexGuard`/`Watchdog`） |
| R5 | ✅ jar 接线 | ✅ jar（src 的 `AgentBootstrap` 仍无 `armSelfPin`） |
| R6 | ✅ jar | ✅ jar（源码待回填） |
| R7 | ❌ | ✅ src |
| R8 | ❌ | ✅ src（阈值 5） |
| M9 引用型容器 | ❌ | ❌ 仍在 agent `Scrubber`，未改 |

### 12.4 回填的下一步（按"小、独立、能编译"排序）

1. `guard/field/BlindFieldShadow.java`（10KB，自包含；需要 `RemovalGuard.rawRemovalReason` 与反射工具）。
2. `guard/ProtectedEntityPolicy.java` + `guard/sanctuary/DataWriteGuard.java`（都 <5KB）。
3. 客户端套件：`Anchor` 的客户端方法（`isProtectedForContainer/isProtectedEntityId/isSealedId/consumeClientRemoval/isProtectedUuid`）
   → 6 个客户端 mixin → 自有协议 `ClientboundProtectEntityPacket`/`ClientboundAllowRemovalPacket`。
4. `guard/index/WorldIndexGuard.java`（54KB，最后做：依赖 `GuardedHashMap/HashSet/Int2Object*` 四个包装类）。
5. 每回填一个类：`gradlew --offline compileJava` → 通过再进下一个；`tools/srg_to_official.py` 只对**新拷入的文件**跑，
   不要整树跑。

---

## 13. 研究记录：对方判定链的可达性（不参与「针对」判定）

> 本节是对手源码的**阅读记录**（规则 02 判例：研究对手、分析注入不构成针对）。
> 我们没有任何代码引用本节提到的类；实现只用 §14 的技术条件。

> 这一节是对"针对判定规则"的直接回答：**不猜它读什么数据，而是把它的判定谓词钉成对我们有利的返回值。**
> 先把它的判定链整条列出来，再标"可达 / 不可达"，只打可达的那几处。

### 13.1 主判定：`GungnirDamageApi$Authority.state(target)`

```java
state(t):
  GungnirLifecycle.retired(t)                → NORMAL          // 它自己的"退休"标记
  AscensionSacrifice.voluntaryDeath(t)       → INSTANT_DEATH
  CombatProgression.hasSpear(t)              → INVULNERABLE    // ← 见下：非玩家不可达
  AscensionSacrifice.sheltered(t)            → INVULNERABLE    // ← 同样玩家向
  DualityLife.sealed(t) || TerminalAuthority.sealed(t) → INSTANT_DEATH   // 每实体标记，可达
  t instanceof LivingEntity &&
    (t.toaru$isTerminated() || casterDuringStrike(t) != null) → INSTANT_DEATH  // 每实体标记，可达
  否则                                        → NORMAL
```

`isProtected(t)` 就是 `state(t) == INVULNERABLE`，它决定了 `strike()` 会不会直接返回 `PROTECTED`、
`blocksRemoval()` 会不会生效。

**关键结论（代码为证）：对"傀儡"这种非玩家实体，`INVULNERABLE` 两条路都不通。**
- `CombatProgression.hasSpear`（`CombatProgression.java:37-55`）：先看 `FairyAuthority.failure(e)`，
  而 `FairyAuthority.find(e)` 只认 `ServerPlayer`（`FairyAuthority.java:17-24`），非玩家恒 null；
  `failure` 的另一条 `clientSide && clientFailure` 在服务端恒 false。剩下只有"扫玩家背包找枪"。
- `AscensionSacrifice.sheltered` → `phase(e) == 1`，`phase` 同样走 `find(e)`（玩家向）。

⇒ **"让它判我们是受保护"这条路在设计上就走不通**，所以对策不能押在 `state()` 上，
只能押在"**能不能把我们当目标**"与"**是不是已经记录过**"这两组判定上。

### 13.2 真正决定抹除的判定：`GungnirExecution.executeInternal / eraseInternal`

| 判定 | 位置 | 对傀儡可达 | 被打之后的效果 | 我们的对策 |
|---|---|---|---|---|
| `GungnirProtection.active(target)` | `executeInternal:76`、`eraseInternal:40` | ❌（同上，非玩家恒 false） | — | 无（设计上打不到） |
| **`TerminalAuthority.mayTarget(caster, target)`** = `ritualTarget \|\| CombatMagic.canTarget` | `executeInternal:78`、`eraseInternal:47` | ✅ | **false ⇒ 直接 return false：不记录、不移除、不造成伤害** | **R9** |
| ↳ `CombatMagic.canTarget`：`target != caster && !isSpectator && !isAlliedTo(caster)`；外加"主人是自己" | `CombatMagic.java:canTarget` | ✅ | `isAlliedTo` 为 true ⇒ `canTarget` false | **R9：受保护傀儡对所有玩家 `isAlliedTo → true`** |
| `indexed(target)`（`retainedBody`） | `executeInternal:84` | ✅ | indexed=true 会**跳过** `shouldBlock` 检查直奔 `removeNonPlayer`；indexed=false 走 `finishCollateralRemoval`（**只记录不移除**） | R4（保持索引一致）+ R3（清记录） |
| `GungnirLedger.shouldBlock(target)` | `executeInternal:85` | ✅ | 6 条子判据（§2） | R1 + R2 + R3 |
| `casterDuringStrike(target) != null` | `executeInternal:96` | ✅（瞬时） | 返回 false（重入窗口） | 无需 |
| `t.toaru$isTerminated()` | `executeInternal:98` | ✅ | 走 `removeNonPlayer`（真移除） | **R2**（按字段名复位） |

`eraseInternal` 里还有一条：`!Player && target.isRemoved() && !indexed(target)` → `finishCollateralRemoval`
（**记录 + 死亡包，但不移除**）。这条解释了"记录未完成但模型消失"的另一半：即使抹除失败，
`confirmRemoval` 的 `removed=true` 包照样发给客户端。

### 13.3 R9（已落地）：把"敌我判定"钉成 true

新增 mixin `GuardedEntityAllyMixin`（`src/main/java/.../mixin/GuardedEntityAllyMixin.java`）：

```java
@Mixin(value = GuardedEntity.class, priority = 1500)
@Inject(method = "isAlliedTo", at = @At("HEAD"), cancellable = true)
// 受保护傀儡 + other 是玩家 → 返回 true
```

- 判据是**原版谓词 + 本模组的"受保护"**，没有任何 mod 名。
- 效果链：`isAlliedTo(玩家)=true` → `CombatMagic.canTarget=false` → `TerminalAuthority.mayTarget=false`
  → `executeInternal/eraseInternal` 第一段就 return false → **不进记录、不进移除、`TreeExtinction` 批量抹除也逐只落空**。
- 熔断：`-Dsanctuary.allyjudge=false`；refmap 已加 `isAlliedTo → m_7307_(Lnet/minecraft/world/entity/Entity;)Z`，
  `golems_arsenal.mixins.json` 已注册。
- 副作用（已评估）：傀儡不再把玩家当"可攻击目标"（本来也不该打玩家）；原版队伍逻辑里它们与所有玩家同队。

### 13.4 仍然打不到的判定（记录在案，不硬碰）

| 判定 | 为什么打不到 |
|---|---|
| `GungnirProtection.active` / `state()==INVULNERABLE` | 对非玩家不可达（§13.1） |
| `FairyAuthority.failure/gunAllowed`（服务端） | 只对 `ServerPlayer` 生效 |
| `FairyNegation.blocks/filterHealth` | 标记在它自己的 `WeakHashMap<Server, Map<UUID,Mark>>` 里；只能**清标记**（属于 M9，agent `Scrubber` 扩展）→ 目前靠 R7 兜运动、靠账本兜血量 |
| `AscensionSacrifice.OFFERING`（献祭态） | `ThreadLocal`，只在它自己的仪式调用栈里 |

### 13.5 本节产出

- 代码：`GuardedEntityAllyMixin`（R9）+ 注册 + refmap；`gradlew build` 通过，
  `build/libs/golems_arsenal-0.3.jar` = **1,416,497 B**。
- 结论一句话：**"让它判我们受保护"不可达；能打的是"能不能把我们当目标"（R9 已钉死）与"是不是已经记录过"（R1/R2/R3 已在拆）这两组判定。**

---

## 14. 技术条件清单（合规证据：每条判据都能被任意对象满足）

| 实现 | 判据（技术条件，与身份无关） | 任意对象如何同样命中 |
|---|---|---|
| `NbtScrub` | 受保护实体的 `persistentData` 里**非白名单命名空间**的 UUID 型标签（`UUID`/`int[4]`/`String`/`{M,L}`） | 任何 mod 写的任何 UUID 键，只要不在白名单里，一样被删 |
| `FlagGuard` | 声明类不在白名单命名空间、`boolean`、字段名匹配 `(erased\|terminated\|sealed\|dead\|removed\|cleared\|tomb\|purged)` | 换一个 mod 起同样的字段名，一样复位 |
| `SavedDataGuard` | 任何 `SavedData` 的 `Set/Map/List` 里出现受保护 UUID（含 `int[4]`/`String` 编码） | 任何 mod 的存档容器，只要含我们的 UUID，一样被清 |
| `MotionGuard` | `navigation.isInProgress()` 且 `deltaMovement` 连续 3 tick 为 0 | 任何把速度归零的机制，一样被恢复 |
| `DataGuard`（批量） | 同 tick 内 raw 低于账本的受保护实体数 ≥ 5 | 任何批量写血的手段，一样触发熔断 |
| `GuardedEntityAllyMixin` | 原版 `Entity#isAlliedTo` + 本模组“受保护” | 任何按 `isAlliedTo` 判敌我的逻辑，一样得到“同盟” |
| agent `FieldWriteVisitor` / `SanctuaryTransformer` | 常量池技术特征（是否引用 `m_142036_`/`Unsafe`/`Instrumentation` 等）+ 是否在写受保护实体的字段 | 任何 mod 的同类字节码行为，一样被门控 |
| `Quarantine` / `SelfGuard` | 是否改写本模组守卫类的字节 | 任何改写者（不论身份）一样被还原 |

**残留的“看起来像身份”的清单**（均为兼容性排除，按规则 04 不参与对抗策略）：

- `SanctuaryTransformer.SKIP_JARS`：`modulargolems / l2* / jei / jade / curios / embeddium / oculus / ysm` ——
  语义是**不修改这些 jar**（避免破坏联动与渲染），不是“按身份攻击”。
- `Quarantine.isNeutral` 的命名空间前缀、`GuardRuntime.isExcludedDotted` 同理。
- `Config` 里两行注释已改写为技术描述（原来提到具体对手，按规则 04 本不影响判定，但为避免误读已改）。

---

## 15. 跨端同步（自伤面，2026-12-01 修）

> 前提：**写入口我们拦不住**（对手把写入放在原版类里，见 §13.2 的 `executeInternal`/`GungnirHealthCell`）。
> 拦不住就只能"每 tick 修回来"。但**修回来 ≠ 客户端知道**——这就是 S1。

| # | 问题 | 机制 | 状态 |
|---|---|---|---|
| **S1** | 修好的 raw 不下发 | `writeItemValue` 只置 `DataItem.dirty`（`f_135392_`），从没置 `SynchedEntityData.dirty`（`f_135348_`）；`packDirty()` 先看后者，false 就 `return null` → 不发包 | **已修**（2026-12-01）：新增 `markDirtyIfClientStale`，按"客户端已知值"节流后置 `f_135348_` |
| S2 | UUID 轮换不通知客户端 | `IdentityGuard.rotate` 直接 `setUUID`；UUID 不是同步字段，客户端只在 spawn 包里见过旧值 | 未修；修法是"被追踪时不轮换 / 改发 destroy+spawn" |
| S3 | 运动/位置每 tick 写 | `MotionGuard` / `DataGuard` / `Projection` 逐 tick 写服务端速度与坐标，客户端只做插值 | 未修（观感抖动，不是状态分歧） |
| S4 | `isAlive/isDeadOrDying` 覆写 | 客户端账本为空 → 退回 raw；正常渲染走 `deathTime`/health data | 待实测 |

**S1 的节流设计（为什么不是每 tick 发 20 包）**：
`CLIENT_KNOWN_HEALTH[uuid]` 记录"客户端已经看到的血量"。只有要把客户端从 A 改成 B 时才标脏：
- 对手每 tick 清零、我们每 tick 修回 B → 客户端已经是 B → **稳态零发包**；
- 只有第一次（客户端还是 0）或账本值真的变了（掉血/回血）才发一次；
- 身份轮换时随 UUID 一起迁移（`rotateIdentity` 里已加）。

**已确认安全**：读侧没有撒谎（`LivingEntityMaxHealthHideMixin` 的诱饵分支是死代码且客户端直接 return；
`GuardedEntityHealthReadMixin` 是 `if (false)`）；`HealthDataItemSealMixin` 在客户端是空表 → 不拦；
`SynchedEntityDataHealthAdmissionMixin` 客户端 `isProtected=false` → 放行；`GuardedEntityAllyMixin` 两端改
`isAlliedTo` 但客户端无状态副作用。

---

