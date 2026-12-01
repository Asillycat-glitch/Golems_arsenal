# 拦不住写入时的理论改进（2026-12-01）

> **2026-12-01 更正**：本文的"客户端权威"设计在防御线里已有部分实现
> （`ClientAuthorityEvents` / `ClientIndexEvents` / `RawHealthSync` / `ProtectedEntityPolicy`，
> 位于 `golems_arsenal-generic` worktree）。本文应作为"还缺什么"的对照，而不是"从零要做"。
> 结论以 [HANDOFF §0](HANDOFF-2026-11-30-SANCTUARY.md) 为准。

> 前提（已被实测确认）：对手把血量写在自己的类里、代码被 mixin 合并进原版类，
> 我们的方法门/字段门**看不见**，agent 层的 `VANILLA_GATES` 又是空的。
> 结论：**"拦写入"这条路不可能做全**，所以改进方向不是更快的拦截，而是**让被写的那个值不再具有权威性**。
>
> 合规前提：下面所有设计只依赖"**我们自己的实体 + 原版类**"，不引用、不反射、不匹配任何第三方身份
> （符合 WWG 细判 01–07：技术条件判定）。

---

## 1. 一句话架构

```
服务端：账本 = 唯一权威（已有 HealthLedger / SEALED_HEALTH）
        ↓ 我们自己的包（不是原版 SetEntityData）
客户端：ClientAuthority = 本地权威副本
        ↓ 覆盖读侧（getHealth / getMaxHealth / isDeadOrDying / isAlive）
        ↓ 拦掉会改变"存在性"的包（remove / death event / health 数据条目）
表现：原版 SynchedEntityData 里的血量降级为"投影"，它变成 0 不再产生任何后果
```

关键判断：**原版血量槽只当显示投影**；一旦所有决策（死亡、移除、AI、渲染）都不读它，
对手每 tick 清零就只是"把投影弄脏"，我们每 tick 修一次即可，**修不上客户端也不会掉血**。

---

## 2. 服务端：权威与同步

```java
// guard/authority/HealthAuthority.java
public final class HealthAuthority {
    /** 唯一权威值（已有 HealthLedger 的 expected 就是它，这里只做门面）。 */
    public static float of(AbstractGolemEntity<?, ?> golem) {
        return HealthLedger.expectedOf(golem);
    }

    /** 每次权威值变化 / 每 10 tick / 玩家开始追踪时调用。 */
    public static void sync(AbstractGolemEntity<?, ?> golem) {
        float health = of(golem);
        if (!Float.isFinite(health)) return;
        ProtectState state = new ProtectState(
                golem.getId(), golem.getUUID(), health,
                golem.getMaxHealth(), golem.isRemoved(), golem.tickCount);
        ProtectStateChannel.sendToTracking(golem, state);      // 我们自己的包
    }
}
```

```java
// guard/authority/ProtectState.java
public record ProtectState(int entityId, UUID uuid, float health, float maxHealth,
                           boolean removed, int serverTick) {}
```

发送时机（都要，缺一个就会留下时间窗）：
1. `EntityJoinLevelEvent`（受保护 + 有主）；
2. 账本值变化（`HealthLedger.onDamage/onHeal` 之后）；
3. 每 10 tick 兜底；
4. 玩家 `StartTracking`（重连/换维度/重载区块后必须重发）。

## 3. 客户端：本地权威 + 读侧覆盖

```java
// client/ClientAuthority.java
public final class ClientAuthority {
    private static final Map<Integer, ProtectState> BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, ProtectState> BY_UUID = new ConcurrentHashMap<>();

    public static void accept(ProtectState s) {           // 收到我们的包
        BY_ID.put(s.entityId(), s);
        BY_UUID.put(s.uuid(), s);
    }

    public static ProtectState get(Entity e) {
        ProtectState s = BY_ID.get(e.getId());
        if (s != null && s.uuid().equals(e.getUUID())) return s;
        return BY_UUID.get(e.getUUID());
    }

    public static float health(Entity e, float fallback) {
        ProtectState s = get(e);
        return s == null ? fallback : s.health();
    }

    public static boolean protectedEntity(Entity e) { return get(e) != null; }
}
```

读侧覆盖（4 个方法，全部是原版方法，不涉及任何第三方类）：

```java
@Mixin(LivingEntity.class)   // 仅客户端生效：判 level().isClientSide
public abstract class ClientAuthorityHealthMixin {
    @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
    private void ga$health(CallbackInfoReturnable<Float> cir) {
        if (!((Object) this instanceof AbstractGolemEntity<?, ?> g)) return;
        cir.setReturnValue(ClientAuthority.health(g, g.getHealth()));
    }

    @Inject(method = "isDeadOrDying", at = @At("HEAD"), cancellable = true)
    private void ga$dead(CallbackInfoReturnable<Boolean> cir) {
        if (ClientAuthority.protectedEntity((Entity) (Object) this)) cir.setReturnValue(false);
    }

    @Inject(method = "isAlive", at = @At("HEAD"), cancellable = true)
    private void ga$alive(CallbackInfoReturnable<Boolean> cir) {
        if (ClientAuthority.protectedEntity((Entity) (Object) this)) cir.setReturnValue(true);
    }

    @Inject(method = "getMaxHealth", at = @At("HEAD"), cancellable = true)
    private void ga$max(CallbackInfoReturnable<Float> cir) {
        ProtectState s = ClientAuthority.get((Entity) (Object) this);
        if (s != null) cir.setReturnValue(s.maxHealth());
    }
}
```

**死亡动画**：原版客户端 `LivingEntity.tick()` 里 `deathTime++` 的条件就是 `isDeadOrDying()`
（已经被上面覆盖），再加一道保险：

```java
@Mixin(LivingEntity.class)
public abstract class ClientDeathAnimationMixin {
    @Shadow private int deathTime;
    @Inject(method = "tick", at = @At("TAIL"))
    private void ga$keepAlive(CallbackInfo ci) {
        if (ClientAuthority.protectedEntity((Entity) (Object) this)) this.deathTime = 0;
    }
}
```

**存在性**：客户端两条会真正删实体的路都要拦（只按 id/uuid 判，不看是谁发的包）：

```java
@Mixin(ClientLevel.class)
public abstract class ClientRemoveGuardMixin {
    @Inject(method = "removeEntity", at = @At("HEAD"), cancellable = true)
    private void ga$noRemove(int id, Entity.RemovalReason reason, CallbackInfo ci) {
        if (ClientAuthority.byId(id) != null) ci.cancel();
    }
}

@Mixin(ClientPacketListener.class)
public abstract class ClientRemovePacketGuardMixin {
    @Inject(method = "handleRemoveEntities", at = @At("HEAD"), cancellable = true)
    private void ga$noPacket(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci) {
        if (ClientAuthority.anyInPacket(packet)) ci.cancel();   // 只取消"含受保护 id"的那一包
    }
}
```

**数据包里的血量条目**：即使原版 `SetEntityData` 把 0 送过来也不怕（读侧已经不读了），
但如果要连"血条闪烁"都消掉，可以在 `ClientPacketListener#handleSetEntityData` 里把
`DATA_HEALTH_ID` 那一条从包里剔掉（我们已有同类实现可参考）。

## 4. 服务端兜底：把"每 tick 修"降级为纯投影

```java
// 已有的 DataGuard.converge 就够，只改两点：
// 1) 只在"投影值与权威值不同"时才写（避免每 tick 无谓写）；
// 2) 写完调 HealthAuthority.sync(golem)（S1 已实现"仅客户端未知时发包"）。
```

于是链路变成：

| 层 | 角色 | 被对手写入 0 时 |
|---|---|---|
| `HealthLedger.expected` | **权威** | 不受影响（不读 raw） |
| `SynchedEntityData` 血量 | 投影 | 每 10 tick 或变化时被拉回；客户端**不读它做决策** |
| 客户端 `ClientAuthority` | 本地权威 | 只由我们的包更新 |
| `deathTime` / `removeEntity` | 存在性 | 被客户端门拦 |
| 快照重建（`Anchor`） | 最后兜底 | 真被删了也能重建 |

## 5. 为什么这是"拦不住"时的正解

1. **不依赖时间窗**：不靠"比它快"（周期性重打/更快修复），而是让被写坏的值**不再参与任何判定**。
2. **不依赖身份**：判据只有"这是本模组受保护实体 + 原版方法"，符合规则 01–07。
3. **不依赖 agent**：纯 mod 层（mixin + 自有包）即可；agent 只保留"守卫类自保护"。
4. **可验证**：验收只看三件事——客户端血条是否恒等于账本、`deathTime` 是否恒为 0、
   `removeEntity` 是否从不发生在受保护 id 上。

## 6. 落点清单（实现顺序）

| # | 文件 | 依赖 | 工作量 |
|---|---|---|---|
| 1 | `guard/authority/ProtectState.java` + `ProtectStateChannel.java` | 无 | 小 |
| 2 | `client/ClientAuthority.java` | 1 | 小 |
| 3 | `mixin/ClientAuthorityHealthMixin` / `ClientDeathAnimationMixin` | 2 | 小 |
| 4 | `mixin/ClientRemoveGuardMixin` / `ClientRemovePacketGuardMixin` | 2 | 中（`ClientboundRemoveEntitiesPacket` 的 id 集读取） |
| 5 | `HealthAuthority.sync` 接四个时机 | 1 | 小 |
| 6 | `DataGuard` 改成"仅差异写 + 写后 sync" | 5 | 小 |

> 注：`build/recover-1130` 里的 `ProtectedEntityPolicy` / `ClientProjectionSync` / `ClientboundProtectEntityPacket`
> 就是这套东西的旧版本，可以直接对着抄结构（但**不要**引用其类名，按本文件重写成"我们自己的实体"版本）。

---

## 7. 直写防御的「防御面」调控（只保护自己的傀儡）

### 7.1 问题的形状

要拦的是 `DataItem.f_135391_` 的 **PUTFIELD**（见对方 `toaru$writeHealthValue`）。这个 PUTFIELD 位于
**原版类 `SynchedEntityData$DataItem`** 内部，所以：
- 方法级门（`setValue`/`set`/`assignValue`）全部无效；
- 只能在该类的字段写上做门；
- 而 `DataItem` 在 1.20.1 **没有指回实体的字段**，写点上唯一可靠的信息是 **"这个 DataItem 实例是谁"**。

### 7.2 三种防御面（选 A）

| 方案 | 判据 | 覆盖面 | 误伤 | 可行性 |
|---|---|---|---|---|
| **A 实例登记**（选它） | 该 `DataItem` 实例在"受保护血格"身份集里 | 只保护我们登记过的傀儡血格 | **0**：别人的 DataItem 从不登记 | 高（热路径一次哈希） |
| B accessor + 值 | `accessor == DATA_HEALTH_ID` 且新值 < 当前 | 所有生物的血格 | 中：别的 mod 的伤害/治疗同步会被丢 | 高 |
| C 反查实体 | 从 DataItem 找 owner entity | 精确 | 0 | 低：1.20.1 的 `DataItem` 没有 back-ref |

方案 A 的判据是"**实例身份**"，不是"字段名 + 值"——既最小化影响，也不会因为别人改写法而失效。

### 7.3 落地：mod 登记 + agent 门（两侧各一处）

mod 侧（登记，零热路径成本）：

```java
// Sanctuary.onJoinLevel（已有 sealHealthItem 的地方）
Object item = DamageAdmission.healthItemOf(golem);   // DataItem，已能算出来
if (item != null) AgentBridge.protectDataItem(item); // 反射 → GuardRuntime.protectDataItem

// 离开世界 / 取消保护时
AgentBridge.forgetDataItem(item);
```

agent 侧（门，热路径一次身份查询）：

```java
// GuardRuntime
public static void protectDataItem(Object item)   { if (item != null) PROTECTED_DATA_ITEMS.add(item); }
public static void forgetDataItem(Object item)    { PROTECTED_DATA_ITEMS.remove(item); }

private static boolean denyField(Object target, String site) {
    if (trusted() || target == null) return false;
    if (site.endsWith(".f_135391_")) {
        // ← 原来这里是"任何 DataItem 都不许写"，现在收窄成"只拦登记过的血格"
        return PROTECTED_DATA_ITEMS.contains(target);
    }
    if (!isProtected(target)) return false;
    ...
}
```

transformer 侧（只对这一个类、只对 PUTFIELD，栈中立）：

```java
private static final Set<String> VANILLA_FIELD_CLASSES =
        Set.of("net/minecraft/network/syncher/SynchedEntityData$DataItem");

boolean vanillaField = VANILLA_FIELD_CLASSES.contains(className);
// forced；visitMethod 里只包 FieldOnlyVisitor（只改 FIELD_RULES 命中的 PUTFIELD，不碰方法调用）
```

### 7.4 生命周期与不变量

| 时机 | 动作 | 不变量 |
|---|---|---|
| 傀儡进世界（`EntityJoinLevelEvent`） | `protectDataItem(item)` | 登记早于任何外部写入 |
| 身份轮换（`IdentityGuard.rotate`） | **不用重登记** | DataItem 实例不变，UUID 变了不影响身份集 |
| 离开世界 / 解除保护 | `forgetDataItem(item)` | 集合只增不减会泄漏；`WeakHashMap` 兜底 |
| 我们自己的修复写 | 走 `writeRawHealth` 的反射路径 | 反射不经过被改写的 PUTFIELD，天然不被自己的门拦 |
| 原版 `set`/`heal` 对受保护傀儡 | 被门丢弃 | 血量只经账本 + `writeRawHealth` 变化 |
| 其它实体/其它 mod | 不登记 → 全放行 | **防御面 = 我们登记过的实例** |

### 7.5 影响面自检（必须三条同时成立才算"只保护自己"）

1. **类级**：只改 `SynchedEntityData$DataItem` 一个类，只改 `f_135391_` 一个字段的 PUTFIELD；
2. **实例级**：`PROTECTED_DATA_ITEMS` 只由 `Anchor.liveSnapshot()` 里的实体登记；别的实体永远不命中；
3. **行为级**：非登记实例的写入路径与未装 agent 时**完全一致**（`denyField` 直接 `return false`）。

### 7.6 熔断

- agent：`-Dsanctuary.dataitem=false`（整个字段门关闭）；
- mod：`AgentBridge` 调用失败只记一次日志，不影响登记之外的任何逻辑；
- 若发现别的 mod 同步异常：先关 agent 开关验证，再把登记集缩小到"只在 ENFORCE 模式下的玩家傀儡"。
