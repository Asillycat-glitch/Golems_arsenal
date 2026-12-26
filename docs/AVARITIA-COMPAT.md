# 无尽贪婪（Re-Avaritia）联动：无尽装甲升级（4 级）

> 适用分支：`main`（功能侧）。物品注册无条件，配方用 `forge:mod_loaded`（avaritia）门控；
> 数值/判定都只用 id 与事件，不引用 Avaritia 的编译期类。

## 1. 一件升级，最高 4 级

| 物品 | modifier id | 最高等级 | 每级属性 | 4 级合计 |
|---|---|---|---:|---:|
| `golems_arsenal:infinity_armor_upgrade` | `golems_arsenal:infinity_armor` | 4 | +5 护甲 / +1 韧性 / +1 击退抗性 | 20 护甲 / 4 韧性 / 4 击退抗性 |

- 同一件升级物品往同一只傀儡上**重复装 4 件**，等级叠到 4 级（`GolemWeaponUpgradeItem` 的 1 级 ×4，
  与 E 罐、炎拳等可叠升级同一套 `ModifierInstance` 汇总逻辑）。
- 4 级合计属性与 Re-Avaritia 1.4.1 的 `ModArmorMaterial.INFINITY_ARMOR` 整套一致
  （头盔 3 / 胸甲 8 / 护腿 6 / 靴子 3 = 20 护甲，每件 1 韧性、1 击退抗性）。
- 属性走 `AttributeGolemModifier` 的 `AttrEntry`（`getValue(level) = value × level`），
  即和别的傀儡属性升级同一条结算管线。

## 2. 4 级：无尽套装的无敌

参考对象（Re-Avaritia 1.4.1）：

- `ToolUtils.isInfinite(LivingEntity)`：遍历四个 `EquipmentSlot.Type.ARMOR` 槽，**四个槽必须全是
  `InfinityArmorItem`** 才返回 true；
- `InfinityHandler.onAttacked(LivingAttackEvent)`：命中者 `isInfinite` 且伤害源不是
  `avaritia:infinity` → `event.setCanceled(true)`。

傀儡侧的复刻（`GolemInfinityArmorModifier`）：

- 升级等级达到 `FULL_SET_LEVEL = 4` 时：
  - 任何来源的 `LivingAttackEvent` 若伤害类型不是 `avaritia:infinity` 就取消；
  - `LivingHurtEvent` 再兜一层（清空 amount），防有些路径绕过 LivingAttackEvent。
- 效果等价于无尽甲套装：**除「无尽」伤害外全部免疫**，包括 `/kill` 这类
  `bypasses_invulnerability` 的伤害（Avaritia 自己也是这么判的，只认 `avaritia:infinity`）。
- 1~3 级只有属性、没有无敌；4 级才触发（与无尽甲必须凑满四件一致）。

## 3. 配方

一个无序合成，`avaritia` 未加载时不加载（`forge:mod_loaded`）：

```
avaritia:infinity_ingot + modulargolems:empty_upgrade → golems_arsenal:infinity_armor_upgrade
```

装 4 件（4 份该物品）到同一只傀儡上即为 4 级。想改价格改这一个 json 即可。

## 4. 边界 / 备注

- 无敌判定不看傀儡是否穿无尽甲，只看 `infinity_armor` 升级等级是否达到 4。
- 全套后 `LivingAttackEvent` 会被取消，依赖攻击事件的其它模组效果也不会触发——这与装备无尽甲一致。
- 想改触发等级改 `GolemInfinityArmorModifier.FULL_SET_LEVEL`（同时改它的 maxLevel）。
