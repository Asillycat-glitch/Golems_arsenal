# 决定记录：放开 hurt / 事件门（2026-12-04）

## 背景

目前 mod 层对"受保护傀儡"的伤害有三类介入：

1. **身份类拒绝**：`denyOwner` / `denyAlly` / `denyUnattributed` / `denyOperation`
   （`SanctuaryRules`，事件层 `LivingAttackEvent`）；
2. **结算层**：`LivingEntityHealthAdmissionMixin`、`SynchedEntityDataHealthAdmissionMixin`、
   `ActuallyHurtGuardMixin`、`GuardedEntity*GuardMixin`；
3. **数值兜底**：账本 + `hard_lock` + `DataGuard` 每 tick 拉回。

## 决定

- **伤害数值不设我们自己的上限**。"10000 伤害灌死傀儡"这类，交由**宿主（Modular Golems）自己的限伤**处理，
  我们不重复实现第二套数值上限；
- **后续会放开 hurt / 事件门的"数值"部分**（让普通 `hurt` 正常结算、由宿主限伤接管），
  只保留：
  - 停身份类拒绝（主人 / 同主 / 来路不明 / 操作级）；
  - 停直写门（`DataItemFieldGate`）与移除/索引门；
  - 停读侧掩护（`isRemoved` / `getRemovalReason` / `getHealth` 的假值）。
- 本次**尚未实现**放开，只记录方向；当前线上行为不变。

## 一个随之删除的文件

`mixin/LivingEntityMaxHealthHideMixin.java`（读侧把 `getMaxHealth()` 变成 `ReadShield.DECOY`，
让"最大生命小于攻击者就秒杀"那一类武器算错）。

- **删除原因**：它从未被 `mixins.json` 列出（即从未生效），refmap 里对应的条目也是死的；
  验证脚本 `tools/verify-defense.ps1` 每次都会报 WARN，属于噪音；
- **何时需要恢复**：如果放开 hurt/事件后，仍要对付"读最大生命做判据"的秒杀武器，
  就从 git 历史取回该文件，并在 `mixins.json` 的 `mixins` 列表和
  `refmap.json` 里补回条目（`getMaxHealth → Lnet/minecraft/world/entity/LivingEntity;m_21233_()F`）；
- 删除提交：见本次提交（`docs/DECISION-2026-12-04-HURT-RELAX.md` 同提交）。

## 验证

删除后 `tools/verify-defense.ps1` 输出 `RESULT: OK (0 WARN)`。
