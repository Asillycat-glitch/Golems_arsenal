# Spore（真菌感染：孢子）联动

> 适用分支：`main`（功能侧）。全部代码在没有装 Spore 时不会加载：
> `CompatDispatch` 用 `ModList.get().isLoaded("spore")` 门控，
> `compat/spore/**` 不引用任何 Spore 编译期类（id / NBT / 反射）。

## 1. 做了什么

### 1.1 傀儡会用真菌武器

- `data/modulargolems/tags/items/large_golem_weapons.json`：补入 Spore 的 16 把近战武器与
  `infected_bow` / `infected_crossbow`（金属傀儡因此能装备；人形傀儡本来就能拿任意主手物品）。
- `SporeWeapons.onGolemMeleeDamage`：傀儡近战走 `Mob#doHurtTarget`，**不会调用
  `ItemStack#hurtEnemy`**（只有玩家挥砍会）。Spore 武器的突变、命中特效全写在
  `Item#hurtEnemy` 里，所以原来傀儡拿着也只是把白板剑。
- **不扣耐久**：
  - `ItemStack#hurtEnemy(target, player)` 会在 `Item#hurtEnemy` 返回 true 后扣 1 点耐久；
  - `Item#hurtEnemy` 在 Spore 的实现里还会对 `tooHurt`（耐久剩不到 10）的武器走
    `hurtTool` 扣额外耐久。
  
  所以这里两边都不调，而是用反射直接调 `SporeWeaponData#doEntityHurtAfterEffects(stack, target, attacker)`
  ——那正是 Spore 自己的 `hurtEnemy` 用来结算武器突变 / 击退的那一段，纯特效、无耐久。

### 1.2 傀儡装备可以突变

- `SporeMutations.onEntityInteract`：玩家手持 Spore 的突变注射器 **右键傀儡**：
  - 武器注射器（`vampiric / calcified / bezerk / toxic / rotten`）→ 主手武器；
  - 护甲注射器（`reinforced / skeletal / drowned / charred`）→ 四格护甲；
  - `spore:mutation_syringe`（随机突变）→ 在“有武器 / 有护甲”之间随机选一边再随机一种；
  - 成功消耗一支，创造模式不消耗。
- `SporeMutations.onItemStackedOnOther`：物品栏里“注射器 + 装备”的两种点击方向都支持：
  - **方向 A（Spore 原版）**：手持注射器，**右键**点物品栏里的装备
    （对应 `Item#overrideStackedOnOther`）；
  - **方向 B（实际操作常用）**：先点起要突变的装备拿在鼠标上，**左键或右键**点物品栏里的
    注射器（对应 `Item#overrideOtherStackedOnMe`）。

  Spore 的注射器只在 `Item#overrideStackedOnOther` 里认 Spore 自家护甲/武器，对其它装备点不动；
  Forge 在这两个 Item 钩子之前统一发 `ItemStackedOnOtherEvent`，这里补上非 Spore 装备：

  > **Forge 1.20.1 的坑（MinecraftForge#10781）**：`ForgeHooks.onItemStackedOn` 的调用点传的是
  > `(槽位堆叠, 鼠标堆叠)`，事件构造器却把它们命名成 `(carriedItem, stackedOnItem)`，所以
  > `getCarriedItem()` 实际是槽位里的那叠、`getStackedOnItem()` 才是鼠标上的那叠。
  > 之前按字面用这两个 getter，代码实际只实现了“鼠标拿装备、右键槽位注射器”（方向 B），
  > Spore 原版的“鼠标拿注射器、右键装备”（方向 A）当然就点不动。现在用
  > `event.getSlot().getItem()` 当锚点判断鼠标堆叠，不再依赖 getter 的名字。
  - 护甲针：`ArmorItem`，或 `IGolemEquipmentItem` 且 `getSlot()` 是 HEAD / CHEST / LEGS / FEET
    ——覆盖联动模组的金属傀儡护甲，例如 `modulargolems:apocalyptium_*`（神金傀儡甲）；
  - 武器针：剑 / 斧 / 三叉戟，或 `IGolemEquipmentItem` 且 `getSlot()` 是 MAINHAND
    （`MetalGolemWeaponItem`、本家傀儡剑等）；
  - `mutation_syringe`：按目标类别随机；
  - 客户端与服务端都做同样的本地修改（客户端会预测容器点击，不同步会出手持物数量问题）；
    声音和 Spore 自己的注射器一样走 `Player#playNotifySound(spore:syringe_inject)`（客户端本地播、
    服务端只给操作者本人发声音包），右键傀儡和物品栏点击两条路径都会播；创造模式不消耗。

  > 神金傀儡甲这类装备是金属傀儡的 `MetalGolemArmorItem`（`IGolemEquipmentItem`，护甲槽），
  > 之前只有“右键傀儡改四格护甲”这一条入口；在背包里把它当普通物品点注射器则没反应。
- Spore 自家装备写 Spore 的 `agent.mutation`（枚举 id），Spore 自己的物品逻辑直接生效；
  傀儡装配系装备写自己的 NBT `GolemsArsenalSporeMutation`（字符串），由本模组按 Spore 数值复刻：

| 类型 | 突变 | 效果（对齐 Spore 2.2.0j） |
|---|---|---|
| 武器 | 摄元 vampiric | 命中时若傀儡未满血，回复 2 点 |
| 武器 | 钙化 calcified | 命中后沿傀儡视线击退并强制同步速度（hurtMarked） |
| 武器 | 狂暴 bezerk | 30% 几率给傀儡 60 tick 的速度 / 力量 / 饱和之一 |
| 武器 | 剧毒 toxic | 目标中毒 60 tick，等级 II |
| 武器 | 腐化 rotten | 目标凋零 60 tick，等级 II |
| 护甲 | 强壮 reinforced | 该件护甲值 ×1.2，移速 −0.01 |
| 护甲 | 骨刺 skeletal | 该件护甲值 ×0.8、韧性 +1，移速 +0.01 |
| 护甲 | 渊流 drowned | 泳速 +0.25（每件）、受到火焰伤害 +25%（每件） |
| 护甲 | 焦化 charred | 受到火焰伤害 −25%（每件） |

> 说明：Spore 的 `CALCIFIED` 原版有 `hurtMarked` + 按朝向推；这里按傀儡朝向推。
> 护甲属性（护甲/韧性/移速/泳速）不是挂在傀儡身上的临时属性，而是在 Forge 的
> `ItemAttributeModifierEvent` 里改装备自己的属性修饰符（位置对应 Spore 的
> `SporeBaseArmor#getAttributeModifiers`）：物品提示里的数值会直接变化，Modular Golems 的
> `IGolemEquipmentItem#getGolemModifiers → ItemStack#getAttributeModifiers` 也会自动吃到；
> 不再每 20 tick 同步。焦化的火伤倍率不是属性，仍在受击事件里结算。

### 1.3 L2 冰雪伤害 / 寒流接入 Spore 的寒冷规则

不再自己写任何伤害倍率或“适应穿透”。Spore 2.2.0j 的事实：

- **冰冻伤害 ×5**来自原版机制：`LivingEntity#hurt` 里
  `source.is(IS_FREEZING) && type.is(FREEZE_HURTS_EXTRA_TYPES)` 时 ×5；
  `minecraft:freeze` 同时在原版 `bypasses_armor` 里，所以这 5× 不吃护甲。
- **适应**里没有“冰冻例外”：适应后的 `Sieger` / `Grakensenker` 在各自 `hurt()` 里对**所有**
  伤害乘 0.7 / 0.8（冰冻也吃）；`Hohlfresser` 只对火/熔岩减半；`Gazenbrecher` 适应后火免。
  也就是说“冷弱点不可适应”指的是 **×5 本身不被适应抹掉**，而不是“绕过适应的 0.7/0.8”。
- **冻伤**：孢子生物真正的寒冷状态。冻伤每 80 tick 造成一次 `minecraft:freeze` 伤害
  （因此吃 ×5），且 `EvolvingInfected` 在带冻伤时会暂停进化；冻伤要造成伤害需
  `效果等级 ≥ 生物耐寒档`（感染体 0、进化体 1、超进化 2、异常 3、灾厄 4、适应灾厄 5）。

据此：

- `data/minecraft/tags/damage_type/is_freezing.json`：把 `l2complements:freeze` 加进
  `minecraft:is_freezing`。L2 的冰冻伤害因此自动吃孢子生物的 5×。
- `SporeCold.onEffectAdded`：**寒流（`l2complements:frozen`）被挂到孢子生物身上时**，
  按寒流**同样的时长与等级**补一份 Spore 的冻伤。
  - 感染体系原本就会因为寒流的 `setIsInPowderSnow(true)` 被 Spore 的
    `applyColdWeaknessEffects` 自动补冻伤（等级 0）；但灾厄系（Calamity → UtilityEntity）
    没有这条检查，寒流对它们原本完全失效——这个适配器主要补这一块。
  - 是否生效读 Spore 自己的配置 `SConfig.SERVER.weaktocold`
    （“Should the infected be weak to cold?”），关掉时完全不插手。
- 不再给“目标带寒流”的普通命中额外乘伤害；不再改 Spore 的适应减伤。

### 1.4 寒流的原版细雪伤害

寒流（`IceEffect`）每 tick 调 `setIsInPowderSnow(true)`。这会让目标按原版细雪规则冻结，
冻结伤害是 `minecraft:freeze`（本来就在 `is_freezing` 里、无视护甲），孢子生物吃 ×5。
这条路径**本来就有用**，不需要我们加什么；它也不经过我们的任何处理器（伤害源没有攻击者）。

## 2. 配置（`config/golems_arsenal-common.toml` → `[spore]`）

| 键 | 默认 | 含义 |
|---|---|---|
| `mutations_enabled` | `true` | 是否允许用 Spore 注射器给傀儡装备上突变 |
| `frozen_to_frostbite` | `true` | 寒流挂到孢子生物上时，是否同步补 Spore 冻伤（时长/等级照搬寒流；是否生效还看 Spore 自己的 `weaktocold`） |

## 3. 排错点 / 已知边界

- 只联动 **Spore 的武器与护甲突变**（`SporeWeaponData` / `SporeArmorData` 这套）；
  Spore 的“手术台缝合”不走这里。
- 寒流→冻伤适配器是**全局**的（任何来源给孢子生物上寒流都会触发），不限于傀儡。
- 大傀儡武器标签文件是整份拷贝（与本模组既有的 `large_golem_weapons.json` 做法一致），
  Modular Golems 更新该标签时要把它新增的条目手动带进来。
- Spore 的 `doEntityHurtAfterEffects` 方法名若在更新中变化，反射会静默失效（武器特效哑火、
  不崩），届时改 `SporeCompat.applySporeWeaponEffects` 里的方法名即可。
