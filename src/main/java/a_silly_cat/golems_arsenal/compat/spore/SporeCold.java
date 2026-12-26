package a_silly_cat.golems_arsenal.compat.spore;

import a_silly_cat.golems_arsenal.Config;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.MobEffectEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * L2Complements「寒流」→ Spore「冻伤」的适配器。
 *
 * <p>寒流本身不造成伤害（L2C 的 IceEffect 每 tick 只做两件事：减速，以及
 * {@code setIsInPowderSnow(true)}）。孢子生物真正的“寒冷”状态是 Spore 自己的冻伤：
 * 冻伤用 {@code minecraft:freeze} 结算伤害，所以自然吃孢子生物的 5× 冰冻弱点；
 * 而且 {@code EvolvingInfected} 在带冻伤时会暂停进化。</p>
 *
 * <p>Infected 系在细雪里会自己检查 {@code isInPowderSnow} 并补冻伤（寒流正好把它标成细雪中），
 * 但灾厄系（Calamity → UtilityEntity）没有这条检查，寒流对它们原本完全失效。这里在
 * 寒流被挂到孢子生物身上时，按寒流同样的时长/等级补一份冻伤，把寒流接进 Spore 自己的寒冷规则：
 * 伤害倍率、护甲穿透、耐寒档位、进化暂停全都交给 Spore 原逻辑，不再自己算任何倍率。</p>
 */
final class SporeCold {

    private SporeCold() {
    }

    static void register() {
        MinecraftForge.EVENT_BUS.register(new SporeCold());
    }

    @SubscribeEvent
    public void onEffectAdded(MobEffectEvent.Added event) {
        if (!Config.SPORE_FROZEN_TO_FROSTBITE.get()) {
            return;
        }
        LivingEntity target = event.getEntity();
        if (target.level().isClientSide()) {
            return;
        }
        MobEffect frozen = SporeCompat.frozenEffect();
        MobEffectInstance source = event.getEffectInstance();
        if (frozen == null || source.getEffect() != frozen) {
            return;
        }
        if (!SporeCompat.isFungus(target)) {
            return;
        }
        // 尊重 Spore 自己的 "Should the infected be weak to cold?"：关掉时完全不插手。
        if (!SporeCompat.weakToCold()) {
            return;
        }
        MobEffect frostbite = SporeCompat.frostbiteEffect();
        if (frostbite == null) {
            return;
        }
        // 寒流的时长与等级原样交给冻伤。冻伤等级要 ≥ 目标的耐寒档才会掉血
        // （感染体 0 … 灾厄 4 / 已适应灾厄 5），这一档位判断留给 Spore。
        target.addEffect(new MobEffectInstance(frostbite, source.getDuration(), source.getAmplifier()));
    }
}
