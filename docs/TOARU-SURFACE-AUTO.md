# toaru 注入面自动清单（脚本生成，勿手改）

源文件数: 79；分类计数: 其它=38、玩家侧=13、客户端呈现=11、世界/实体管理=6、索引/追踪=4、血量/死亡=4、血量数据槽=3

| # | 类 | @Mixin 目标 | 注入注解 → method/target | 关键调用 | 分类 |
|---|---|---|---|---|---|
| 1 | `GungnirBossContextMixin.java` | `ServerLevel` | @Redirect: `tickNonPassenger`, `INVOKE`, `Lnet/minecraft/world/entity/Entity;tick()V`, `INVOKE`<br>@Redirect: `tickPassenger`, `INVOKE`, `Lnet/minecraft/world/entity/Entity;rideTick()V`, `INVOKE` | — | 世界/实体管理 |
| 2 | `GungnirDropJoinMixin.java` | `EntityJoinLevelEvent` | @Inject: `<init>`, `RETURN` | — | 世界/实体管理 |
| 3 | `GungnirServerLevelAccess.java` | `ServerLevel` | @Accessor: `entityManager`<br>@Accessor: `entityTickList`<br>@Accessor: `players`<br>@Invoker: `addEntity` | EntityTickList | 世界/实体管理 |
| 4 | `GungnirServerLevelMixin.java` | `ServerLevel` | @Inject: `removePlayerImmediately`, `HEAD`<br>@Inject: `tickNonPassenger`, `HEAD`<br>@Inject: `tickPassenger`, `HEAD` | — | 世界/实体管理 |
| 5 | `TreePhaseLevelMixin.java` | `Level` | @Inject: `setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z`, `HEAD`<br>@Inject: `tickBlockEntities`, `HEAD` | — | 世界/实体管理 |
| 6 | `TreePhaseServerMixin.java` | `ServerLevel` | @Inject: `tickNonPassenger`, `HEAD`<br>@Inject: `tickChunk`, `HEAD`<br>@Redirect: `tick`, `INVOKE`, `Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V`, `INVOKE` | — | 世界/实体管理 |
| 7 | `AscensionExperienceMixin.java` | `LivingEntity` | @Inject: `dropExperience`, `HEAD` | — | 其它 |
| 8 | `AscensionFinalDeathMixin.java` | `ForgeHooks` | — | — | 其它 |
| 9 | `AscensionPickupMixin.java` | `ItemEntity` | @Inject: `playerTouch`, `HEAD` | — | 其它 |
| 10 | `AscensionServerClockMixin.java` | `MinecraftServer` | @Inject: `tickChildren`, `RETURN`<br>@Inject: `stopServer`, `HEAD` | — | 其它 |
| 11 | `DualityAttributeMixin.java` | `AttributeInstance` | — | — | 其它 |
| 12 | `DualityLifeMixin.java` | `LivingEntity` | — | getHealth, isAlive, isDeadOrDying, setHealth | 其它 |
| 13 | `GungnirArcaneAgentHealthMixin.java` | — | @Inject: `forceSetHealth(Ljava/lang/Object;F)V`, `forceSetHealthNow(Ljava/lang/Object;F)V`, `HEAD`<br>@Inject: `forceSetMaxHealth(Ljava/lang/Object;F)V`, `HEAD`<br>@Inject: `forceSetHealth(Ljava/lang/Object;FF)V`, `HEAD` | fullHealth | 其它 |
| 14 | `GungnirArcaneEntityGuardMixin.java` | — | @Inject: `shouldBlockAdd(Ljava/lang/Object;)Z`, `shouldBlockCreate(Ljava/lang/Object;)Z`, `HEAD`<br>@Inject: `shouldBlockRemove(Ljava/lang/Object;)Z`, `HEAD` | — | 其它 |
| 15 | `GungnirArcaneMutationScopeMixin.java` | — | @Inject: `canMutate(Lnet/minecraft/world/entity/player/Player;)Z`, `canRender(Lnet/minecraft/world/entity/player/Player;)Z`, `canScan(Lnet/minecraft/world/entity/player/Player;)Z`, `HEAD` | — | 其它 |
| 16 | `GungnirArcaneProtectionSourceMixin.java` | — | @Inject: `levelOf(Lnet/minecraft/world/item/ItemStack;)F`, `HEAD`<br>@Inject: `levelOf(Lnet/minecraft/world/entity/player/Player;)F`, `HEAD` | — | 其它 |
| 17 | `GungnirArcaneStackProtectionMixin.java` | — | @Inject: `isProtectedSword(Lnet/minecraft/world/item/ItemStack;)Z`, `isProtected(Lnet/minecraft/world/item/ItemStack;)Z`, `HEAD` | — | 其它 |
| 18 | `GungnirBossCreationMixin.java` | `EntityType` | @Redirect: `create(Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/entity/Entity;`, `INVOKE`, `INVOKE` | — | 其它 |
| 19 | `GungnirBossEventMixin.java` | `ServerBossEvent` | @Inject: `<init>`, `RETURN`<br>@Inject: `addPlayer`, `HEAD`<br>@Inject: `setProgress`, `HEAD`<br>@Inject: `setVisible`, `HEAD` | — | 其它 |
| 20 | `GungnirBossIdentityMixin.java` | `BossEvent` | @Inject: `<init>`, `RETURN` | — | 其它 |
| 21 | `GungnirBossPacketMixin.java` | `ClientboundBossEventPacket` | @Inject: `createAddPacket`, `HEAD` | Clientbound | 其它 |
| 22 | `GungnirBossTrackingMixin.java` | `ServerEntity` | @Redirect: `addPairing`, `INVOKE`, `Lnet/minecraft/world/entity/Entity;startSeenByPlayer(Lnet/minecraft/server/level/ServerPlayer;)V`, `INVOKE` | — | 其它 |
| 23 | `GungnirClientRemovalCallbackMixin.java` | — | @Inject: `<init>`, `RETURN` | ClientLevel | 其它 |
| 24 | `GungnirClientRemovalCallbackMixin.java` | — | @Inject: `<init>`, `RETURN` | ClientLevel | 其它 |
| 25 | `GungnirCooldownMixin.java` | `ItemCooldowns` | @Inject: `addCooldown`, `HEAD`<br>@Inject: `isOnCooldown`, `HEAD`<br>@Inject: `getCooldownPercent`, `HEAD` | — | 其它 |
| 26 | `GungnirDeathHookMixin.java` | `ForgeHooks` | @Inject: `onLivingDeath`, `HEAD`<br>@Inject: `onLivingDeath`, `RETURN` | forceZeroHealth | 其它 |
| 27 | `GungnirEntityMixin.java` | `Entity` | @Inject: `<init>`, `RETURN`<br>@Inject: `load`, `RETURN`<br>@Inject: `saveWithoutId`, `RETURN`<br>@Inject: `saveWithoutId`, `HEAD`<br>@Inject: `setInvulnerable`, `HEAD`<br>@Inject: `unsetRemoved`, `HEAD`<br>@Inject: `remove`, `setRemoved`, `HEAD`<br>@Inject: `setUUID`, `HEAD`<br>@Inject: `setPose`, `HEAD`<br>@Inject: `setId`, `HEAD`<br>@Inject: `setLevel`, `HEAD`<br>@Inject: `isInvulnerableTo`, `HEAD` | setPos, setRemoved | 其它 |
| 28 | `GungnirEntityMixin.java` | `Entity` | @Inject: `<init>`, `RETURN`<br>@Inject: `load`, `RETURN`<br>@Inject: `saveWithoutId`, `RETURN`<br>@Inject: `saveWithoutId`, `HEAD`<br>@Inject: `setInvulnerable`, `HEAD`<br>@Inject: `unsetRemoved`, `HEAD`<br>@Inject: `remove`, `setRemoved`, `HEAD`<br>@Inject: `setUUID`, `HEAD`<br>@Inject: `setPose`, `HEAD`<br>@Inject: `setId`, `HEAD`<br>@Inject: `setLevel`, `HEAD`<br>@Inject: `isInvulnerableTo`, `HEAD` | setPos, setRemoved | 其它 |
| 29 | `GungnirFinalLifeReadMixin.java` | `LivingEntity` | — | getHealth, getMaxHealth, isAlive, isDeadOrDying | 其它 |
| 30 | `GungnirL2MinionMixin.java` | — | @Inject: `tick`, `HEAD` | — | 其它 |
| 31 | `GungnirMobAttackMixin.java` | `Mob` | — | — | 其它 |
| 32 | `GungnirOmniAccessMixin.java` | — | @Inject: `checkAccess`, `HEAD`<br>@Inject: `performPrivilegedAction`, `HEAD` | — | 其它 |
| 33 | `GungnirOmniContainerRemovalMixin.java` | — | @Inject: `deleteEntity`, `HEAD` | — | 其它 |
| 34 | `GungnirOmniDamageMixin.java` | — | @Inject: `forceHurt`, `HEAD`<br>@Inject: `forceSetHealth`, `setAllSyncedHealthData`, `setAllHealthFields`, `HEAD`<br>@Inject: `forceSetRemoved`, `forceRemove`, `forceRemoveNoLeaveLevelCalls`, `HEAD`<br>@Inject: `forceRemoveNoPacket`, `HEAD` | — | 其它 |
| 35 | `GungnirOmniEventBusMixin.java` | — | @Inject: `post`, `HEAD` | — | 其它 |
| 36 | `GungnirOmniHealthDeltaMixin.java` | — | @Inject: `setHealthDelta`, `addHealthDelta`, `HEAD`<br>@Inject: `obtainHealthDelta`, `HEAD`<br>@Inject: `checkEntityDead`, `HEAD` | setHealth | 其它 |
| 37 | `GungnirOmniMetaAdmissionMixin.java` | — | @Inject: `add`, `HEAD` | — | 其它 |
| 38 | `GungnirOmniRenderBridgeMixin.java` | — | @Inject: `post`, `HEAD` | — | 其它 |
| 39 | `GungnirPlayerDropsHookMixin.java` | `ForgeHooks` | — | — | 其它 |
| 40 | `GungnirRemovalCallbackMixin.java` | — | @Inject: `<init>`, `RETURN`<br>@Inject: `onRemove`, `HEAD` | — | 其它 |
| 41 | `GungnirRemovalReadMixin.java` | `Entity` | — | — | 其它 |
| 42 | `GungnirScreenOpenMixin.java` | `Minecraft` | @Inject: `tick`, `HEAD`<br>@Inject: `setScreen`, `HEAD` | — | 其它 |
| 43 | `GungnirTerminalInventoryReadMixin.java` | `Inventory` | — | — | 其它 |
| 44 | `MimirWaterColorMixin.java` | `BiomeColors` | @Inject: `getAverageWaterColor`, `HEAD` | ClientLevel | 其它 |
| 45 | `AscensionClientRespawnMixin.java` | `ClientPacketListener` | — | Clientbound | 客户端呈现 |
| 46 | `GungnirBossOverlayMixin.java` | `BossHealthOverlay` | @Inject: `update`, `HEAD`<br>@Inject: `render`, `HEAD` | Clientbound | 客户端呈现 |
| 47 | `GungnirClientLevelAccess.java` | `ClientLevel` | @Accessor: `entityStorage` | ClientLevel | 客户端呈现 |
| 48 | `GungnirClientLevelAccess.java` | `ClientLevel` | @Accessor: `entityStorage` | ClientLevel | 客户端呈现 |
| 49 | `GungnirClientLevelMixin.java` | `ClientLevel` | @Inject: `addEntity`, `HEAD`<br>@Inject: `removeEntity`, `HEAD` | ClientLevel, removeEntity | 客户端呈现 |
| 50 | `GungnirClientLevelMixin.java` | `ClientLevel` | @Inject: `addEntity`, `HEAD`<br>@Inject: `removeEntity`, `HEAD` | ClientLevel, removeEntity | 客户端呈现 |
| 51 | `GungnirDeathScreenInitMixin.java` | `DeathScreen` | @Invoker: `init` | — | 客户端呈现 |
| 52 | `GungnirFrameGuardMixin.java` | `GameRenderer` | @Inject: `render`, `HEAD` | — | 客户端呈现 |
| 53 | `GungnirScreenRenderMixin.java` | `Screen` | @Inject: `renderWithTooltip`, `HEAD` | — | 客户端呈现 |
| 54 | `TreeVoidBlockEntityMixin.java` | `BlockEntityRenderDispatcher` | @Inject: `render`, `HEAD` | — | 客户端呈现 |
| 55 | `TreeVoidRenderMixin.java` | `LevelRenderer` | @Inject: `renderChunkLayer`, `renderSky`, `renderClouds`, `renderSnowAndRain`, `HEAD`<br>@Inject: `renderEntity`, `HEAD` | — | 客户端呈现 |
| 56 | `AscensionCloneMixin.java` | `ServerPlayer` | @Inject: `restoreFrom`, `RETURN` | — | 玩家侧 |
| 57 | `AscensionInventoryMixin.java` | `Player` | @Inject: `dropEquipment`, `HEAD` | — | 玩家侧 |
| 58 | `GungnirLocalFinalReadMixin.java` | `LocalPlayer` | — | getHealth, isAlive, isDeadOrDying | 玩家侧 |
| 59 | `GungnirLocalLifeReadMixin.java` | `LocalPlayer` | — | ClientLevel | 玩家侧 |
| 60 | `GungnirPlayerAnchorMixin.java` | `Player` | @Inject: `addAdditionalSaveData`, `RETURN`<br>@Inject: `readAdditionalSaveData`, `RETURN` | — | 玩家侧 |
| 61 | `GungnirPlayerHealthReadMixin.java` | `Player` | — | fullHealth, getHealth | 玩家侧 |
| 62 | `GungnirPlayerListMixin.java` | `PlayerList` | — | — | 玩家侧 |
| 63 | `GungnirPlayerProtectionMixin.java` | `Player` | @Inject: `hurt`, `HEAD`<br>@Inject: `actuallyHurt`, `HEAD`<br>@Inject: `die`, `HEAD` | — | 玩家侧 |
| 64 | `GungnirPlayerTransitionMixin.java` | `ServerPlayer` | — | — | 玩家侧 |
| 65 | `GungnirServerFinalReadMixin.java` | `ServerPlayer` | — | getHealth, isAlive, isDeadOrDying | 玩家侧 |
| 66 | `GungnirServerLifeReadMixin.java` | `ServerPlayer` | — | — | 玩家侧 |
| 67 | `GungnirServerPlayerProtectionMixin.java` | `ServerPlayer` | @Inject: `<init>`, `RETURN`<br>@Inject: `hurt`, `HEAD`<br>@Inject: `die`, `HEAD` | — | 玩家侧 |
| 68 | `GungnirTerminalPlayerEquipmentMixin.java` | `Player` | — | — | 玩家侧 |
| 69 | `GungnirClientEntityManagerMixin.java` | `TransientEntitySectionManager` | @Inject: `addEntity`, `HEAD` | EntityLookup | 索引/追踪 |
| 70 | `GungnirEntityManagerMixin.java` | `PersistentEntitySectionManager` | @Inject: `addEntityWithoutEvent`, `HEAD` | EntityLookup, remove( | 索引/追踪 |
| 71 | `GungnirLookupMixin.java` | `EntityLookup` | — | EntityLookup, remove( | 索引/追踪 |
| 72 | `GungnirTickIndexMixin.java` | `EntityTickList` | — | EntityTickList, remove( | 索引/追踪 |
| 73 | `GungnirLivingEntityMixin.java` | `LivingEntity` | @Inject: `getHealth`, `HEAD`<br>@Inject: `setHealth`, `HEAD`<br>@Inject: `heal`, `HEAD`<br>@Inject: `isAlive`, `HEAD`<br>@Inject: `isDeadOrDying`, `HEAD`<br>@Inject: `tick`, `HEAD`<br>@Inject: `hurt`, `HEAD`<br>@Inject: `actuallyHurt`, `HEAD`<br>@Inject: `die`, `HEAD` | forceZeroHealth, fullHealth, getHealth, isAlive, isDeadOrDying | 血量/死亡 |
| 74 | `GungnirLivingEntityMixin.java` | `LivingEntity` | @Inject: `getHealth`, `HEAD`<br>@Inject: `setHealth`, `HEAD`<br>@Inject: `heal`, `HEAD`<br>@Inject: `isAlive`, `HEAD`<br>@Inject: `isDeadOrDying`, `HEAD`<br>@Inject: `tick`, `HEAD`<br>@Inject: `hurt`, `HEAD`<br>@Inject: `actuallyHurt`, `HEAD`<br>@Inject: `die`, `HEAD` | forceZeroHealth, fullHealth, getHealth, isAlive, isDeadOrDying | 血量/死亡 |
| 75 | `GungnirLootMixin.java` | `LivingEntity` | @Inject: `dropAllDeathLoot`, `HEAD`<br>@Inject: `dropAllDeathLoot`, `RETURN` | dropAllDeathLoot | 血量/死亡 |
| 76 | `ProgressionCombatMixin.java` | `LivingEntity` | @Inject: `die`, `HEAD`<br>@ModifyVariable: `setHealth`, `HEAD` | setHealth, writeHealth | 血量/死亡 |
| 77 | `DualityHealthCellMixin.java` | `DataItem` | — | setValue, writeHealth, writeHealthValue | 血量数据槽 |
| 78 | `GungnirHealthCellMixin.java` | `DataItem` | @Inject: `getValue`, `HEAD`<br>@Inject: `value`, `HEAD`<br>@ModifyVariable: `setValue`, `HEAD` | fullHealth, setValue, writeHealth, writeHealthValue | 血量数据槽 |
| 79 | `GungnirSynchedDataMixin.java` | `SynchedEntityData` | @Inject: `<init>`, `RETURN`<br>@Inject: `getItem`, `RETURN`<br>@Inject: `assignValues`, `HEAD`<br>@ModifyVariable: `set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V`, `HEAD` | assignValues, fullHealth, isHealthData, writeHealth, writeHealthValue | 血量数据槽 |
