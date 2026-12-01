# toaru 攻击面全量清单（2026-11-30）

> **2026-12-01 更正**：文末"源码缺失/未回填"的措辞已作废——防御源码在
> `golems_arsenal-generic`（`defense/generic-t1`）。攻击面清单本身（76 个 mixin、七类注入目标）
> 仍以 jar 反编译为准，可继续使用。

> 直接回答上一轮的疑问：**不是全部。** `HANDOFF-2026-11-30-SANCTUARY.md` §1.3 只覆盖了「血量写入 + 移除」这一条链
> （本文的 A 类）。按 jar 全量枚举，toaru 有 **76 个 mixin**，分布在 7 类注入目标上，其中 **5 类我们目前没有任何门**。
>
> 本文件的清单由 `tools/toaru_surface.py` 从反编译源码自动生成，明细表见
> [`TOARU-SURFACE-AUTO.md`](TOARU-SURFACE-AUTO.md)（79 行，含每个 mixin 的 `@Mixin` 目标与 `@Inject/@Redirect/@Accessor` 注入点）。

---

## 0. 枚举方法与完整性

| 项 | 值 |
|---|---|
| toaru jar | `toaru-runes-0.30.5-1.20.1.jar`（49,805,980 B） |
| jar 内 `dev/othinus/toaru/mixin/*.class` | **76**（另有 1 个 `ToaruHealthMixinPlugin`） |
| 之前本地已反编译 | 64 个 java（`_toaru_mxsrc`、`_toaru_mix`） |
| 本轮补齐 | 17 个 → `_toaru_mxsrc2`（Ascension×7、Duality×3、TreePhase/TreeVoid×4、Mimir、ProgressionCombat、plugin） |
| 覆盖 | **81/81**：jar 里每个 mixin 都有可读源码 |

其余包（未逐个读，见 §5）：`client` 54 个类、`ascension` 51 个、`network` 23 个，以及根包里的
`GungnirRuntimeSeal`、`GungnirSessionGuard`、`GungnirVitalAnchor`、`GungnirTickIndex`、`GungnirWorldIndex`。

---

## 1. 七类注入目标（按"我们能不能看见"排序）

| 类 | 目标 | 代表 mixin / 注入点 | 我们现状 |
|---|---|---|---|
| **A 血量与死亡** | `LivingEntity`、`SynchedEntityData`、`DataItem` | `GungnirLivingEntityMixin`（getHealth/setHealth/heal/isAlive/isDeadOrDying/tick/hurt/actuallyHurt/die 共 9 处）、`GungnirSynchedDataMixin`（`assignValues` HEAD + `set(…,Z)` @ModifyVariable，`priority=MAX_VALUE`）、`GungnirHealthCellMixin`（`DataItem.getValue/value` HEAD + `setValue` @ModifyVariable） | **部分**：jar 的 `SynchedDataGuardMixin` 拦 `set/assignValue`；`setValue` 被对方 `@ModifyVariable` 抢；**直写 `GungnirHealthCell` 无门**（`HANDOFF` §7.1–§7.4） |
| **B 移除与索引** | `Entity`、`EntityLookup`、`EntityTickList`、`PersistentEntitySectionManager`、`TransientEntitySectionManager`、`ClientLevel`、`ServerLevel` | `GungnirEntityMixin`（`remove/setRemoved`、`unsetRemoved`、`setLevel`、`setUUID`、`setId`、`setPose`、`isInvulnerableTo`、`load`、`saveWithoutId`）、`GungnirLookupMixin`、`GungnirTickIndexMixin`、`GungnirEntityManagerMixin`（`addEntityWithoutEvent`）、`GungnirClientRemovalCallbackMixin`（`TransientEntitySectionManager$Callback`） | **方法门有效**（`INDEX-DENIED`/`SECTION-DENIED` 有命中），但 **`@Accessor`/`@Invoker` 直取容器绕过全部方法门**（§2.1） |
| **C tick 调度** | `ServerLevel`、`Level`、`LevelTicks` | `GungnirBossContextMixin`：`@Redirect` **`Entity.tick()` / `Entity.rideTick()`**；`GungnirServerLevelMixin`：`tickNonPassenger`/`tickPassenger` HEAD；`TreePhaseServerMixin`：`@Redirect LevelTicks.tick` | **无门**：可以直接不调用实体的 tick（等于冻结/隐形）或让它多 tick 一次（§2.2） |
| **D 身份与客户端 id** | `Entity` | `setUUID` / `setId` / `setLevel`（`GungnirEntityMixin`） | **部分**：`IdentityGuard` 只挂在 `setRemoved` 上；`setUUID`/`setId` 的注入点在原版类里，看不见；`setId` 会打穿所有按 int id 建的客户端判定（§2.3） |
| **E 客户端呈现** | `ClientLevel`、`ClientPacketListener`、`Screen`、`BossEvent`、`Entity`（可见性） | `GungnirClientLevelMixin`（`addEntity`/`removeEntity` HEAD）、`GungnirClientLevelAccess`（`@Accessor entityStorage`）、`GungnirScreenOpenMixin`/`ScreenRenderMixin`、`GungnirBoss*`、`GungnirDeathScreenInitMixin` | **部分**：jar 里有 3 个客户端守卫（拆包/拦 remove/清 deathTime），源码本轮才回收；`entityStorage` 直取不经过 `removeEntity` |
| **F 玩家侧** | `PlayerList`、`ServerPlayer`、`LocalPlayer`、`Player` | `GungnirPlayerListMixin`、`GungnirPlayerAnchorMixin`、`GungnirServerPlayerProtectionMixin`、`GungnirPlayerProtectionMixin`、`GungnirDeathHookMixin`、`GungnirPlayerDropsHookMixin`、`GungnirPlayerTransitionMixin`、`GungnirTerminalInventoryReadMixin`、`GungnirTerminalPlayerEquipmentMixin` | **无门**：影响"傀儡主人是谁""掉落/经验归谁""跨维度转移"，我们的受保护判据正是 `ownerUUID` |
| **G 对外部 mod 守卫的反制** | `flashfur.omnimobs.*`（OmniMobs） | `GungnirOmniContainerRemovalMixin`→`EntityRemovalUtil`、`GungnirOmniHealthDeltaMixin`→`GetHealthModifyUtil`、`GungnirOmniAccessMixin`→`AccessChecker`、`GungnirOmniMetaAdmissionMixin`→`MetapotentFlashfurLevel`、`GungnirOmniEventBusMixin`；**多数带 `priority = Integer.MAX_VALUE`** | **这是最重要的一条**：toaru 有成熟的"直接 mixin 别的 mod 的守卫类并压优先级"的手法（§2.6） |

---

## 2. 本轮新发现的 6 条缺口（此前完全没提）

### 2.1 容器直取：`@Accessor` / `@Invoker` 绕过所有方法门

```java
// GungnirServerLevelAccess（@Mixin(ServerLevel.class)）
@Accessor("entityManager")  ...   // PersistentEntitySectionManager
@Accessor("entityTickList") ...   // EntityTickList
@Accessor("players")        ...
@Invoker("addEntity")       ...   // ServerLevel#addEntity

// GungnirClientLevelAccess（@Mixin(ClientLevel.class)）
@Accessor("entityStorage")  ...   // TransientEntitySectionManager
```

我们的 `IndexGuard`/`RemovalGuard` 全是**方法门**（`ClassInstanceMultiMap.remove`、`EntityLookup.remove`、
`EntityTickList.remove`、`setRemoved`、`onRemovedFromWorld`）。拿到容器引用后可以：
`entityManager.sectionStorage` 直接摘、`entityTickList.active` 直接删、`entityStorage.entityStorage` 直接清，
**一个方法都不经过**。→ P0 必须从"调用点门"升级成"容器自身的结构门/每 tick 反推"。

### 2.2 tick 调度被接管

`GungnirBossContextMixin` 在 `ServerLevel` 上 `@Redirect` 了 `Entity.tick()` 与 `Entity.rideTick()`；
`GungnirServerLevelMixin` 又在 `tickNonPassenger`/`tickPassenger` 的 HEAD 插入。
后果：既能**跳过**某只傀儡的 tick（服务端不再走它的 `LivingEntity.tick` → 我们挂在 tick 上的自愈、冻结、
`toaru$maintainTerminatedState` 全部失效/或反过来只剩对方在跑），也能**重复** tick。
我们所有"每 tick 收敛"（`HealthLedger` HOT、`DataGuard`、`Watchdog`、`SanctuaryMaintain`）都假设
"实体的 tick 一定会发生"，这条假设第一次被打破。

### 2.3 `setId` / `setUUID` 在 `Entity` 内部被注入

`GungnirEntityMixin` 对 `setUUID`、`setId`、`setLevel`、`setPose`、`unsetRemoved` 都做了 HEAD 注入。
- `setId` 改的是**客户端 int id**，而 jar 里的客户端守卫（`ClientLevelRemoveGuardMixin`）判据正是
  `Anchor.isProtectedEntityId(int)` / `consumeClientRemoval(int)` → **id 一变，客户端守卫全部认不出**。
  这可以直接解释"服务端记录是 INCOMPLETE、客户端模型还是消失"。
- `setUUID` 与我们 `IdentityGuard` 的轮换是同一字段，两边会互相覆盖（我们换完它再换回去）。
- `unsetRemoved` 能让 `isRemoved()==true` 的实体"复活"——我们的 `EntityIsRemovedGuardMixin` 只保证
  读侧返回 false，不保证字段本身。

### 2.4 `DataItem` 上是双向争抢，不只是写入

`GungnirHealthCellMixin` 同时注入 `getValue`/`value` 的 **HEAD**（改读）和 `setValue` 的 `@ModifyVariable`（改写入参），
而 `GungnirSynchedDataMixin` 的 `@ModifyVariable` 带 `priority = Integer.MAX_VALUE`。
我们的 `HealthDataItemSealMixin` 是默认优先级 + `@Inject(HEAD, cancellable)`。
**同点注入时高优先级者后应用、位于更内层**，所以"我们 cancel 了它"只在我们的 handler 先执行的路径上成立；
一旦对方改的是**入参**（`@ModifyVariable`）而不是走 `setValue` 的调用，cancel 也无效。

### 2.5 客户端不只有"移除"，还有"呈现接管"

`GungnirScreenOpenMixin`、`GungnirScreenRenderMixin`、`GungnirDeathScreenInitMixin`、`GungnirBossOverlayMixin`、
`GungnirBossPacketMixin`、`TreeVoidRenderMixin`、`MimirWaterColorMixin`（`BiomeColors.getAverageWaterColor`）。
这一类的目的不是杀傀儡，而是**让玩家看到/看不到特定东西**（死亡屏、Boss 条、遮蔽层）。
我们的客户端守卫只处理"实体被删/血量为 0"，不处理"画面被接管"。

### 2.6 toaru 会 mixin 别人的守卫类，并且压 `MAX_VALUE`（对我们最危险）

`GungnirOmni*` 五个 mixin 的目标不是原版，而是 **OmniMobs 的守卫类**：
`EntityRemovalUtil`、`GetHealthModifyUtil`、`AccessChecker`、`MetapotentFlashfurLevel`，
其中多个显式 `priority = Integer.MAX_VALUE`、`remap = false`。

这说明：**toaru 的通用对策就是"找到对手的守卫类，直接 mixin，压优先级"**。
一旦它决定针对本 mod（`a_silly_cat.golems_arsenal.guard.*`），它同样可以：
- mixin `DamageAdmission.allowHealthChange` / `DataWriteGuard.denyDataWrite` 直接返回 true；
- mixin `Anchor.isProtectedForContainer` / `isProtectedEntityId` 返回 false；
- mixin `HealthLedger.expectedOf` 让它返回 raw。

而我们现在的两条反制都**不覆盖自己**：
1. `Quarantine.isNeutral` 把 `a_silly_cat.golems_arsenal.` **整包**列为中立（`Quarantine.java:179-188`）→ 打我们的守卫不会被标；
2. `SelfGuard.OWN_PREFIXES` 只钉 `sanctuary/agent/` 与 `a_silly_cat/golems_arsenal/guard/`，
   但**明确不钉 mixin 包**，且 `armSelfPin()` 无调用者（`HANDOFF` §附录/agent 摘要 D1）→ 只 pin 不还原。

---

## 3. 覆盖结论矩阵

| 向量 | 看得见？ | 拦得住？ | 依据 |
|---|---|---|---|
| `setHealth` / `SynchedEntityData#set` / `assignValue` | 是（mod mixin + jar mixin） | 是（受保护时） | `LivingEntityHealthAdmissionMixin`、`SynchedDataGuardMixin` |
| `DataItem#setValue` | 是 | 部分（对方 `@ModifyVariable` 抢优先级） | `HealthDataItemSealMixin` |
| 直写 `DataItem.value` / `GungnirHealthCell` | **否** | 否（只能每 tick 回写，且回写不下发） | `HANDOFF` §7.1、§7.4 |
| `setRemoved` / `onRemovedFromWorld` / 索引方法 | 是 | 是 | `removal rejected`、`INDEX-DENIED` 有实测 |
| 容器直取（`@Accessor`/`@Invoker`） | **否** | 否 | §2.1 |
| tick 调度（`@Redirect Entity.tick`） | **否** | 否 | §2.2 |
| `setId`（客户端 id） | **否** | 否 | §2.3，且直接解释客户端模型消失 |
| `setUUID` | 部分是（我们自己也写） | 互相覆盖 | §2.3 |
| 客户端呈现接管 | **否** | 否 | §2.5 |
| 对我们守卫类的 mixin 反制 | **否** | 否 | §2.6 |

---

## 4. 源码回收产物（本轮已完成）

| 产物 | 内容 |
|---|---|
| `build/recover-1130/src/**` | **322 个 java**：线上 `golems_arsenal-c2c3-forceregister.jar` 的完整反编译（含 `DataWriteGuard`、`ProtectedEntityPolicy`、`SynchedDataGuardMixin`、`ClientLevelRemoveGuardMixin`、`LivingEntityClientDeathGuardMixin`、`ClientboundSetEntityDataGuardMixin`、`EntityVisibilityGuardMixin`、`PersistentSectionRemovalGuardMixin`、`CompoundTagUuidGuardMixin` 等） |
| `_toaru_mxsrc2/**` | 补回的 17 个 toaru mixin（Ascension×7、Duality×3、Tree×4、Mimir、ProgressionCombat、plugin） |
| `tools/toaru_surface.py` | 注入面提取脚本（可重跑：`python tools/toaru_surface.py docs/TOARU-SURFACE-AUTO.md`） |
| `docs/TOARU-SURFACE-AUTO.md` | 79 行自动明细（目标 / 注入点 / 关键调用 / 分类） |
| `.tmp-tools/vineflower.jar` | Vineflower 1.10.1（反编译器，1,778,509 B） |

用法：`java -jar .tmp-tools/vineflower.jar <jar|dir> <out-dir>`。
注意：反编译产物是**只读参考**，回填 `src/` 时必须人工核对（Vineflower 对 mixin 注解、泛型、记录类的还原有偏差）。

---

## 5. 诚实边界：还没读的部分

> 2026-11-30 第二轮已补读：`GungnirLedger`、`GungnirLineage`、`GungnirSessionGuard`、`GungnirVitalAnchor`、
> `WeakIdentitySet`、`GungnirGuardSync`、`GungnirDeathPayload` → 结论见
> [`TOARU-COUNTER-DESIGN-2026-11-30.md`](TOARU-COUNTER-DESIGN-2026-11-30.md)（权威状态 5 层、记录 6 判据、模型消失 3 通道）。
>
> 2026-11-30 第三轮把整个 jar 反编译完（`_toaru_full`，243 个类），在 counter-design 的 **§8** 又记了三类
> 原清单里没有的手法：**M7 移动/控制锁定（`FairyNegation`）**、**M8 维度级批量抹除（`TreeExtinction`）**、
> **M9 隐藏容器（`WeakHashMap`/`IdentityHashMap`/`WeakIdentitySet`）**。也就是说"七类"仍不是全集。

| 区域 | 规模 | 为什么重要 |
|---|---|---|
| `dev/othinus/toaru/ascension/*` | 51 个类 | 跨维度/克隆/经验/最终死亡。若它把"傀儡"按玩家处理，会绕过所有实体层门 |
| `dev/othinus/toaru/network/*` | 23 个类 | `ClientboundAllowRemovalPacket`、`ClientboundShieldPacket`、`ServerboundResyncPacket` 等自定义包；`ClientCustomPayloadGuardMixin`（jar 有）就是为这个准备的，但源码未读 |
| `GungnirRuntimeSeal` / `GungnirSessionGuard` / `GungnirVitalAnchor` / `GungnirTickIndex` / `GungnirWorldIndex` | 5 个根类 | 它自己的权威侧状态。我们的 `Scrubber` 只清 `static Map/Collection` 里的 UUID，若换成句柄/数组/位图就扫不到 |
| `client/*` 其余 40+ 类 | — | 只读了与移除/呈现相关的 11 个 |

---

## 6. 下一步（按"能不能被打穿"排序）

1. **把门下沉到容器**：`EntitySectionStorage` / `EntityLookup` / `EntityTickList` / `PersistentEntitySectionManager`
   这些类**自身**的 `add/remove` 与内部数组/映射写入要成为门点，而不是只拦调用方的方法调用（对 §2.1）。
2. **tick 自检**：每 tick 记录受保护傀儡的 `tickCount` 是否推进；不推进就判定"被接管"并走重建/换身份（对 §2.2）。
3. **身份双键**：`Anchor` 的客户端判定不要只用 int id，改成 `(int id, UUID)` 双键并在 `setId` 后重新绑定（对 §2.3）。
4. **自守卫覆盖 mixin 包**：`Quarantine` 把 `a_silly_cat.golems_arsenal.guard` 从"中立包"移出；
   `SelfGuard` 把 `mixin/` 包纳入 pin，并让 `armSelfPin()` 真的被调用（对 §2.6）。
5. 读完 §5 的三块（ascension / network / 5 个根类），再决定要不要动客户端呈现层。
