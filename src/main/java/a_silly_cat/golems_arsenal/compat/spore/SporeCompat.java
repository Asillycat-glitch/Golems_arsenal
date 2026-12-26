package a_silly_cat.golems_arsenal.compat.spore;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spore（真菌感染：孢子）联动的公共入口。
 *
 * <p>本包不在编译期依赖 Spore：所有跨模组判断要么走注册表 id / 物品命名空间，要么按 Spore 的
 * 公开接口/方法名反射，因此缺 Spore 时这些类根本不会被注册（见 {@code CompatDispatch}）。</p>
 */
public final class SporeCompat {

    public static final String MODID = "spore";

    /**
     * 挂在非 Spore 傀儡装备上的突变 NBT 键。Spore 自家武器/护甲用 {@code agent.mutation}（int id），
     * 傀儡装配系的装备没有那个接口，只能用我们自己的字符串键，事件侧再翻译成功效。
     */
    public static final String MUTATION_TAG = "GolemsArsenalSporeMutation";

    private static final String SPORE_WEAPON_DATA =
            "com.Harbinger.Spore.Sitems.BaseWeapons.SporeWeaponData";
    private static final String SPORE_ARMOR_DATA =
            "com.Harbinger.Spore.Sitems.BaseWeapons.SporeArmorData";

    /** Spore 的“菌类生物”标签（{@code data/spore/tags/entity_types/fungus_entities.json}）。 */
    public static final TagKey<EntityType<?>> FUNGUS_ENTITIES =
            TagKey.create(Registries.ENTITY_TYPE, new ResourceLocation(MODID, "fungus_entities"));

    private static final ResourceLocation FROZEN_EFFECT_ID =
            new ResourceLocation("l2complements", "frozen");
    private static final ResourceLocation FROSTBITE_EFFECT_ID =
            new ResourceLocation(MODID, "frostbite");

    /**
     * 可以在傀儡近战命中后补跑 Spore 命中特效的近战武器。
     * 只收近战：弓/弩/针管枪走弹射物，不在此列。
     */
    public static final Set<String> MELEE_WEAPONS = Set.of(
            "greatsword", "scythe", "cleaver", "armads", "boomerang", "knife", "maul", "mace",
            "combat_pickaxe", "combat_shovel", "rapier", "reaver", "saber", "sickle", "halberd",
            "infected_spear");

    /** 每个物品类对应的 {@code doEntityHurtAfterEffects} 方法；空 Optional 表示该类没有。 */
    private static final Map<Class<?>, Optional<Method>> HIT_EFFECT_METHODS = new ConcurrentHashMap<>();

    private static MobEffect frozen;
    private static boolean frozenLooked;
    private static MobEffect frostbite;
    private static boolean frostbiteLooked;

    private SporeCompat() {
    }

    public static void register() {
        SporeWeapons.register();
        SporeMutations.register();
        SporeCold.register();
        Golems_arsenal.LOGGER.info("Spore compatibility registered");
    }

    public static boolean isSporeItem(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key != null && MODID.equals(key.getNamespace());
    }

    public static boolean isSporeItemId(ItemStack stack, Set<String> paths) {
        if (stack.isEmpty()) {
            return false;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key != null && MODID.equals(key.getNamespace()) && paths.contains(key.getPath());
    }

    public static boolean isMeleeSporeWeapon(ItemStack stack) {
        return isSporeItemId(stack, MELEE_WEAPONS);
    }

    public static boolean isSporeWeaponItem(Item item) {
        return interfaceInstance(item, SPORE_WEAPON_DATA);
    }

    public static boolean isSporeArmorItem(Item item) {
        return interfaceInstance(item, SPORE_ARMOR_DATA);
    }

    private static boolean interfaceInstance(Item item, String className) {
        try {
            return Class.forName(className).isInstance(item);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isFungus(LivingEntity entity) {
        return entity.getType().is(FUNGUS_ENTITIES);
    }

    /** L2Complements 的“寒流”效果；没装 L2C 时返回 null。 */
    public static MobEffect frozenEffect() {
        if (!frozenLooked) {
            frozen = ForgeRegistries.MOB_EFFECTS.getValue(FROZEN_EFFECT_ID);
            frozenLooked = true;
        }
        return frozen;
    }

    /** Spore 的“冻伤”效果；没装 Spore 时返回 null。 */
    public static MobEffect frostbiteEffect() {
        if (!frostbiteLooked) {
            frostbite = ForgeRegistries.MOB_EFFECTS.getValue(FROSTBITE_EFFECT_ID);
            frostbiteLooked = true;
        }
        return frostbite;
    }

    /**
     * 只跑 Spore 武器（{@code SporeWeaponData}）的命中特效，不跑 {@code Item#hurtEnemy}：
     * 后者在 Spore 的实现里会对“快坏了”的武器走 {@code hurtTool} 扣耐久，而傀儡不该耗耐久。
     * {@code doEntityHurtAfterEffects(stack, target, attacker)} 是 Spore 自己 {@code hurtEnemy}
     * 里拿来结算突变 / 击退的那一段，纯特效、无耐久。
     */
    public static void applySporeWeaponEffects(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        if (stack.isEmpty()) {
            return;
        }
        Item item = stack.getItem();
        Optional<Method> method = HIT_EFFECT_METHODS.computeIfAbsent(item.getClass(), type -> {
            try {
                return Optional.of(type.getMethod("doEntityHurtAfterEffects",
                        ItemStack.class, LivingEntity.class, LivingEntity.class));
            } catch (NoSuchMethodException ignored) {
                return Optional.empty();
            }
        });
        if (method.isEmpty()) {
            return;
        }
        try {
            method.get().invoke(item, stack, target, attacker);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读 Spore 自己的 "Should the infected be weak to cold?"（{@code SConfig.SERVER.weaktocold}）。
     * 反射失败时按原版默认（true）处理：这是 Spore 的开关，不是我们的。
     */
    public static boolean weakToCold() {
        try {
            Class<?> config = Class.forName("com.Harbinger.Spore.Core.SConfig");
            Object server = config.getField("SERVER").get(null);
            Object value = server.getClass().getField("weaktocold").get(server);
            return Boolean.TRUE.equals(value.getClass().getMethod("get").invoke(value));
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 傀儡近战（本体直击、非弹射物）的通用判定。 */
    public static boolean isGolemMelee(AbstractGolemEntity<?, ?> golem,
                                       net.minecraft.world.damagesource.DamageSource source) {
        return source.getEntity() == golem
                && source.getDirectEntity() == golem
                && !source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE);
    }
}
