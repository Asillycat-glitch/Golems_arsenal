package a_silly_cat.golems_arsenal.compat.spore;

import a_silly_cat.golems_arsenal.Config;
import com.google.common.collect.Multimap;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.item.equipments.IGolemEquipmentItem;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.ItemAttributeModifierEvent;
import net.minecraftforge.event.ItemStackedOnOtherEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 傀儡装备的真菌突变。
 *
 * <p>两个入口：</p>
 * <ul>
 *   <li>Spore 自己的突变注射器（{@code vampiric_syringe} 等）：右键傀儡时把突变写到它主手武器
 *       （武器注射器）或四格护甲（护甲注射器）上。Spore 自家装备写 Spore 的 {@code agent.mutation}，
 *       让 Spore 自己的物品逻辑照常生效；傀儡装配的装备写 {@link SporeCompat#MUTATION_TAG}，
 *       由本类按 Spore 的数值复刻。</li>
 *   <li>武器突变在命中时结算（吸元 / 钙化 / 狂暴 / 剧毒 / 腐化）；护甲突变持续生效
 *       （强壮 / 骨刺 / 渊流 / 焦化）。</li>
 * </ul>
 *
 * <p>数值取自 Spore 2.2.0j 的 {@code SporeWeaponData#doEntityHurtAfterEffects} 与
 * {@code SporeBaseArmor} 的属性修正：强壮护甲 ×1.2、骨刺护甲 ×0.8 且韧性 +1、
 * 渊流泳速 +0.25 且火伤 +25%、焦化火伤 −25%。</p>
 */
final class SporeMutations {

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private static final ResourceLocation SPORE_INJECT_SOUND =
            new ResourceLocation("spore", "syringe_inject");

    /** 每个护甲槽一份固定 UUID：同一 UUID 用在不同槽位会互相覆盖属性，必须按槽分开。 */
    private static final Map<EquipmentSlot, UUID> MUTATION_UUIDS = new EnumMap<>(EquipmentSlot.class);

    private record Mutation(boolean armor, String id, int sporeId) {
    }

    private static final Mutation[] WEAPON_MUTATIONS = {
            new Mutation(false, "vampiric", 1),
            new Mutation(false, "calcified", 2),
            new Mutation(false, "bezerk", 3),
            new Mutation(false, "toxic", 4),
            new Mutation(false, "rotten", 5)
    };

    private static final Mutation[] ARMOR_MUTATIONS = {
            new Mutation(true, "reinforced", 1),
            new Mutation(true, "skeletal", 2),
            new Mutation(true, "drowned", 3),
            new Mutation(true, "charred", 4)
    };

    private static final Map<String, Mutation> SYRINGES = new HashMap<>();

    static {
        SYRINGES.put("vampiric_syringe", WEAPON_MUTATIONS[0]);
        SYRINGES.put("calcified_syringe", WEAPON_MUTATIONS[1]);
        SYRINGES.put("bezerk_syringe", WEAPON_MUTATIONS[2]);
        SYRINGES.put("toxic_syringe", WEAPON_MUTATIONS[3]);
        SYRINGES.put("rotten_syringe", WEAPON_MUTATIONS[4]);
        SYRINGES.put("reinforced_syringe", ARMOR_MUTATIONS[0]);
        SYRINGES.put("skeletal_syringe", ARMOR_MUTATIONS[1]);
        SYRINGES.put("drowned_syringe", ARMOR_MUTATIONS[2]);
        SYRINGES.put("charred_syringe", ARMOR_MUTATIONS[3]);
        // Spore 的“突变注射器”：随机武器或护甲突变，按目标身上能突变的东西选。
        SYRINGES.put("mutation_syringe", new Mutation(false, null, 0));
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            MUTATION_UUIDS.put(slot, UUID.nameUUIDFromBytes(
                    ("golems_arsenal:spore_mutation:" + slot.getName())
                            .getBytes(StandardCharsets.UTF_8)));
        }
    }

    private SporeMutations() {
    }

    static void register() {
        MinecraftForge.EVENT_BUS.register(new SporeMutations());
    }

    // ------------------------------------------------------------------ 注射器

    @SubscribeEvent
    public void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (!Config.SPORE_MUTATIONS.get()) {
            return;
        }
        if (!(event.getTarget() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        Player player = event.getEntity();
        ItemStack held = player.getItemInHand(event.getHand());
        Mutation mutation = classify(held);
        if (mutation == null) {
            return;
        }
        if (mutation.id() == null) {
            mutation = pickRandom(golem);
            if (mutation == null) {
                return;
            }
        }
        if (!applyMutation(golem, mutation)) {
            return;
        }
        playInjectSound(player);
        if (!player.getAbilities().instabuild) {
            held.shrink(1);
        }
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    /**
     * 背包里的“注射器 + 装备”点击，两个方向都支持：
     * <ul>
     *   <li><b>方向 A（Spore 原版的写法）</b>：手持注射器，右键点背包里的装备
     *       （对应 {@code Item#overrideStackedOnOther}）；</li>
     *   <li><b>方向 B（用户实际常用的手势）</b>：先点起要突变的装备拿在鼠标上，
     *       左键或右键点背包里的注射器（对应 {@code Item#overrideOtherStackedOnMe}）。</li>
     * </ul>
     *
     * <p>Spore 自己的注射器只在 {@code ArmorSyringe/WeaponSyringe#overrideStackedOnOther} 里
     * 认 Spore 自家护甲/武器，对 Modular Golems 及联动模组的傀儡装备（如神金傀儡甲）点不动；
     * Forge 在这两个 Item 钩子之前统一发 {@link ItemStackedOnOtherEvent}，这里把两个方向都补上。</p>
     *
     * <p>客户端也会本地模拟这次点击，所以两边都改目标堆叠、两边都扣注射器；声音只在服务端放
     * （由服务端发给客户端），和 Spore 自己避免客户端预测不一致的做法一致。</p>
     */
    @SubscribeEvent
    public void onItemStackedOnOther(ItemStackedOnOtherEvent event) {
        if (!Config.SPORE_MUTATIONS.get()) {
            return;
        }
        // Forge 1.20.1 的 ItemStackedOnOtherEvent 两个 getter 是反的：
        // ForgeHooks.onItemStackedOn(carriedItem, stackedOnItem) 在调用点实际收到的是
        // (槽位里的堆叠, 鼠标上拿的堆叠)，所以 getCarriedItem() 拿到的是槽位堆叠、
        // getStackedOnItem() 拿到的是鼠标上的堆叠（MinecraftForge#10781）。
        // 这里用 getSlot().getItem() 当锚点来判断哪个是鼠标上的，不依赖 getter 的名字。
        ItemStack slotStack = event.getSlot().getItem();
        ItemStack carriedStack = event.getStackedOnItem();
        if (carriedStack == slotStack) {
            carriedStack = event.getCarriedItem();
        }
        if (slotStack.isEmpty() || carriedStack.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();

        // 方向 A：手里是注射器，槽位里是装备（Spore 原版，右键）。
        Mutation carriedMutation = classify(carriedStack);
        if (carriedMutation != null) {
            if (event.getClickAction() == ClickAction.SECONDARY) {
                applyStackedClick(event, carriedStack, slotStack, carriedMutation, player);
            }
            return;
        }
        // 方向 B：手里是装备，槽位里是注射器（左键、右键都可以）。
        Mutation stackedMutation = classify(slotStack);
        if (stackedMutation != null) {
            applyStackedClick(event, slotStack, carriedStack, stackedMutation, player);
        }
    }

    /** @param syringe 要消耗的注射器（方向 A 是手持格、方向 B 是背包格里的那支） */
    private void applyStackedClick(ItemStackedOnOtherEvent event, ItemStack syringe, ItemStack target,
                                   Mutation base, Player player) {
        // Spore 自家装备的注射逻辑照旧交给 Spore 自己。
        if (SporeCompat.isSporeItem(target)) {
            return;
        }
        boolean armorTarget = isArmorTarget(target);
        boolean weaponTarget = isWeaponTarget(target);
        Mutation mutation;
        if (base.id() == null) {
            if (!armorTarget && !weaponTarget) {
                return;
            }
            RandomSource random = player.getRandom();
            boolean pickArmor = armorTarget && (!weaponTarget || random.nextBoolean());
            mutation = pickArmor
                    ? ARMOR_MUTATIONS[random.nextInt(ARMOR_MUTATIONS.length)]
                    : WEAPON_MUTATIONS[random.nextInt(WEAPON_MUTATIONS.length)];
        } else if (base.armor() ? !armorTarget : !weaponTarget) {
            return;
        } else {
            mutation = base;
        }
        event.setCanceled(true);
        applyToStack(target, mutation.armor(), mutation);
        if (!player.getAbilities().instabuild) {
            syringe.shrink(1);
        }
        playInjectSound(player);
    }

    /** 非 Spore 护甲：原版护甲/Spore 护甲之外的 ArmorItem，或装在护甲槽里的傀儡装备。 */
    private static boolean isArmorTarget(ItemStack stack) {
        Item item = stack.getItem();
        if (item instanceof ArmorItem) {
            return true;
        }
        return item instanceof IGolemEquipmentItem equip
                && equip.getSlot() != null
                && equip.getSlot().getType() == EquipmentSlot.Type.ARMOR;
    }

    /** 非 Spore 武器：剑/斧/三叉戟，或主手槽的傀儡装备（MetalGolemWeaponItem、本家傀儡剑等）。 */
    private static boolean isWeaponTarget(ItemStack stack) {
        Item item = stack.getItem();
        if (item instanceof SwordItem || item instanceof AxeItem || item instanceof TridentItem) {
            return true;
        }
        return item instanceof IGolemEquipmentItem equip && equip.getSlot() == EquipmentSlot.MAINHAND;
    }

    private static Mutation classify(ItemStack stack) {
        if (!SporeCompat.isSporeItem(stack)) {
            return null;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key == null ? null : SYRINGES.get(key.getPath());
    }

    private static Mutation pickRandom(AbstractGolemEntity<?, ?> golem) {
        boolean hasWeapon = !golem.getMainHandItem().isEmpty();
        boolean hasArmor = hasArmor(golem);
        if (!hasWeapon && !hasArmor) {
            return null;
        }
        boolean armor = hasArmor && (!hasWeapon || golem.getRandom().nextBoolean());
        if (armor) {
            return ARMOR_MUTATIONS[golem.getRandom().nextInt(ARMOR_MUTATIONS.length)];
        }
        return WEAPON_MUTATIONS[golem.getRandom().nextInt(WEAPON_MUTATIONS.length)];
    }

    private static boolean hasArmor(AbstractGolemEntity<?, ?> golem) {
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            if (!golem.getItemBySlot(slot).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean applyMutation(AbstractGolemEntity<?, ?> golem, Mutation mutation) {
        if (mutation.armor()) {
            boolean changed = false;
            for (EquipmentSlot slot : ARMOR_SLOTS) {
                ItemStack stack = golem.getItemBySlot(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                if (applyToStack(stack, true, mutation)) {
                    changed = true;
                }
            }
            return changed;
        }
        ItemStack weapon = golem.getMainHandItem();
        if (weapon.isEmpty()) {
            return false;
        }
        return applyToStack(weapon, false, mutation);
    }

    private static boolean applyToStack(ItemStack stack, boolean armor, Mutation mutation) {
        if (SporeCompat.isSporeItem(stack)) {
            Item item = stack.getItem();
            if (armor && SporeCompat.isSporeArmorItem(item)) {
                writeSporeMutation(stack, mutation.sporeId());
                return true;
            }
            if (!armor && SporeCompat.isSporeWeaponItem(item)) {
                writeSporeMutation(stack, mutation.sporeId());
                return true;
            }
            return false;
        }
        stack.getOrCreateTag().putString(SporeCompat.MUTATION_TAG, mutation.id());
        return true;
    }

    /** 写 Spore 自己的 NBT：{@code agent.mutation = enum id}。 */
    private static void writeSporeMutation(ItemStack stack, int id) {
        CompoundTag root = stack.getOrCreateTag();
        CompoundTag agent = root.getCompound("agent");
        agent.putInt("mutation", id);
        root.put("agent", agent);
    }

    private static String mutationOf(ItemStack stack) {
        if (stack.isEmpty() || !stack.hasTag()) {
            return null;
        }
        CompoundTag tag = stack.getTag();
        if (tag == null) {
            return null;
        }
        String id = tag.getString(SporeCompat.MUTATION_TAG);
        return id.isEmpty() ? null : id;
    }

    // ------------------------------------------------------------------ 武器突变（命中）

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onWeaponHit(LivingDamageEvent event) {
        if (event.getEntity().level().isClientSide()) {
            return;
        }
        DamageSource source = event.getSource();
        if (!(source.getEntity() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        if (!SporeCompat.isGolemMelee(golem, source)) {
            return;
        }
        ItemStack weapon = golem.getMainHandItem();
        // Spore 自家武器的突变由 Spore 的 doEntityHurtAfterEffects 处理（SporeWeapons 补调用）。
        if (SporeCompat.isSporeItem(weapon)) {
            return;
        }
        String id = mutationOf(weapon);
        if (id == null) {
            return;
        }
        LivingEntity target = event.getEntity();
        switch (id) {
            case "vampiric" -> {
                if (golem.getHealth() < golem.getMaxHealth()) {
                    golem.heal(2.0F);
                }
            }
            case "calcified" -> {
                target.hurtMarked = true;
                Vec3 dir = golem.getLookAngle();
                target.push(dir.x * 1.5D, 0.1D, dir.z * 1.5D);
            }
            case "bezerk" -> {
                if (golem.getRandom().nextDouble() < 0.3D) {
                    double roll = golem.getRandom().nextDouble();
                    if (roll < 0.5D) {
                        golem.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 60, 0));
                    } else if (roll < 0.75D) {
                        golem.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 60, 0));
                    } else {
                        golem.addEffect(new MobEffectInstance(MobEffects.SATURATION, 60, 0));
                    }
                }
            }
            case "toxic" -> target.addEffect(new MobEffectInstance(MobEffects.POISON, 60, 1));
            case "rotten" -> target.addEffect(new MobEffectInstance(MobEffects.WITHER, 60, 1));
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ 护甲突变（持续）

    /**
     * 把护甲突变的数值写进装备自己的属性修饰符里，而不是挂到傀儡身上的临时属性。
     *
     * <p>Spore 自己的护甲是在 {@code SporeBaseArmor#getAttributeModifiers(slot, stack)} 里按突变
     * 重新算护甲/韧性/泳速的；Forge 的 {@link ItemAttributeModifierEvent} 在每次
     * {@code ItemStack#getAttributeModifiers} 时都会发，所以这里复刻同一处逻辑：</p>
     * <ul>
     *   <li>物品提示（tooltip 里那行“+X 护甲”）立刻显示突变后的数值；</li>
     *   <li>Modular Golems 的金属傀儡护甲走 {@code IGolemEquipmentItem#getGolemModifiers ->
     *       ItemStack#getAttributeModifiers}，普通护甲走 LivingEntity 的装备属性收集，
     *       两边都会自动把突变后的数值算进傀儡属性，不再需要每 20 tick 同步。</li>
     * </ul>
     *
     * <p>随突变变化的是：强壮护甲 ×1.2 且移速 −0.01；骨刺护甲 ×0.8、韧性 +1 且移速 +0.01；
     * 渊流 +0.25 泳速。焦化的火伤 ×0.75 不是属性，仍在 {@link #onGolemHurt} 里结算。</p>
     */
    @SubscribeEvent
    public void onItemAttributeModifiers(ItemAttributeModifierEvent event) {
        ItemStack stack = event.getItemStack();
        String id = mutationOf(stack);
        if (id == null || SporeCompat.isSporeItem(stack)) {
            return;
        }
        EquipmentSlot slot = armorSlotOf(stack);
        if (slot == null || event.getSlotType() != slot) {
            return;
        }
        UUID uuid = MUTATION_UUIDS.get(slot);
        if (uuid == null) {
            return;
        }
        Multimap<Attribute, AttributeModifier> modifiers = event.getModifiers();
        double armor = additionAmount(modifiers, Attributes.ARMOR);
        switch (id) {
            case "reinforced" -> {
                replaceAddition(event, modifiers, Attributes.ARMOR, uuid,
                        "GolemsArsenal spore reinforced armor", armor * 1.2D);
                event.addModifier(Attributes.MOVEMENT_SPEED, new AttributeModifier(uuid,
                        "GolemsArsenal spore reinforced speed", -0.01D,
                        AttributeModifier.Operation.ADDITION));
            }
            case "skeletal" -> {
                double toughness = additionAmount(modifiers, Attributes.ARMOR_TOUGHNESS);
                replaceAddition(event, modifiers, Attributes.ARMOR, uuid,
                        "GolemsArsenal spore skeletal armor", armor * 0.8D);
                replaceAddition(event, modifiers, Attributes.ARMOR_TOUGHNESS, uuid,
                        "GolemsArsenal spore skeletal toughness", toughness + 1.0D);
                event.addModifier(Attributes.MOVEMENT_SPEED, new AttributeModifier(uuid,
                        "GolemsArsenal spore skeletal speed", 0.01D,
                        AttributeModifier.Operation.ADDITION));
            }
            case "drowned" -> event.addModifier(ForgeMod.SWIM_SPEED.get(), new AttributeModifier(uuid,
                    "GolemsArsenal spore drowned swim speed", 0.25D,
                    AttributeModifier.Operation.ADDITION));
            default -> {
            }
        }
    }

    private static EquipmentSlot armorSlotOf(ItemStack stack) {
        Item item = stack.getItem();
        EquipmentSlot slot = null;
        if (item instanceof ArmorItem armor) {
            slot = armor.getEquipmentSlot();
        } else if (item instanceof IGolemEquipmentItem equip) {
            slot = equip.getSlot();
        }
        return slot != null && slot.getType() == EquipmentSlot.Type.ARMOR ? slot : null;
    }

    private static double additionAmount(Multimap<Attribute, AttributeModifier> modifiers, Attribute attribute) {
        double total = 0.0D;
        for (AttributeModifier modifier : modifiers.get(attribute)) {
            if (modifier.getOperation() == AttributeModifier.Operation.ADDITION) {
                total += modifier.getAmount();
            }
        }
        return total;
    }

    /** 把该属性原有的 ADDITION 值换成突变后的总值（保留其它运算类型的修饰符）。 */
    private static void replaceAddition(ItemAttributeModifierEvent event,
                                        Multimap<Attribute, AttributeModifier> modifiers,
                                        Attribute attribute, UUID uuid, String name, double value) {
        for (AttributeModifier modifier : new ArrayList<>(modifiers.get(attribute))) {
            if (modifier.getOperation() == AttributeModifier.Operation.ADDITION) {
                event.removeModifier(attribute, modifier);
            }
        }
        if (Math.abs(value) > 1.0E-6D) {
            event.addModifier(attribute, new AttributeModifier(uuid, name, value,
                    AttributeModifier.Operation.ADDITION));
        }
    }

    private static void playInjectSound(Player player) {
        SoundEvent sound = ForgeRegistries.SOUND_EVENTS.getValue(SPORE_INJECT_SOUND);
        if (sound != null) {
            // 和 Spore 的 ArmorSyringe/WeaponSyringe 一致：走 Player#playNotifySound。
            // 客户端 LocalPlayer 本地播，服务端 ServerPlayer 只把声音包发给操作者本人；
            // 不再用 level.playSound(null,...) 的广播。
            player.playNotifySound(sound, SoundSource.AMBIENT, 1.0F, 1.0F);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onGolemHurt(LivingHurtEvent event) {
        if (event.getEntity().level().isClientSide()) {
            return;
        }
        if (!(event.getEntity() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        if (!event.getSource().is(DamageTypeTags.IS_FIRE)) {
            return;
        }
        int charred = 0;
        int drowned = 0;
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            String id = mutationOf(golem.getItemBySlot(slot));
            if ("charred".equals(id)) {
                charred++;
            } else if ("drowned".equals(id)) {
                drowned++;
            }
        }
        if (charred == 0 && drowned == 0) {
            return;
        }
        double multiplier = Math.max(0.0D, 1.0D + 0.25D * drowned - 0.25D * charred);
        event.setAmount((float) (event.getAmount() * multiplier));
    }

    // ------------------------------------------------------------------ 提示文本

    @SubscribeEvent
    public void onTooltip(ItemTooltipEvent event) {
        String id = mutationOf(event.getItemStack());
        if (id == null) {
            return;
        }
        event.getToolTip().add(Component.translatable("spore.item.mutation")
                .append(Component.translatable("spore.item.mutation." + id))
                .withStyle(ChatFormatting.DARK_PURPLE));
    }
}
