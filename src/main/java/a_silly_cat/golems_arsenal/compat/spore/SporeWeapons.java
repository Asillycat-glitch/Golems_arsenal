package a_silly_cat.golems_arsenal.compat.spore;

import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 让傀儡真正“会用”真菌武器。
 *
 * <p>傀儡的近战走 {@code Mob#doHurtTarget}，它不会调用 {@code ItemStack#hurtEnemy}（只有玩家挥砍会）。
 * Spore 的武器恰恰把突变、命中特效全写在 {@code Item#hurtEnemy} 里，所以傀儡即使拿着孢子大剑，
 * 突变也永远不会触发。这里在伤害落地后只补跑 Spore 武器的命中特效方法
 * {@code doEntityHurtAfterEffects}。</p>
 *
 * <p><b>不碰耐久</b>：{@code ItemStack#hurtEnemy(target, player)} 会在 {@code Item#hurtEnemy}
 * 返回 true 后扣 1 点耐久；{@code Item#hurtEnemy} 本身在 Spore 里还会对“快坏了”的武器走
 * {@code hurtTool} 扣额外耐久。傀儡不该耗耐久，所以这两层都不调用，只反射调用纯特效方法。</p>
 */
final class SporeWeapons {

    private SporeWeapons() {
    }

    static void register() {
        MinecraftForge.EVENT_BUS.register(new SporeWeapons());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onGolemMeleeDamage(LivingDamageEvent event) {
        if (event.getEntity().level().isClientSide()) {
            return;
        }
        if (!(event.getSource().getEntity() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        if (!SporeCompat.isGolemMelee(golem, event.getSource())) {
            return;
        }
        ItemStack weapon = golem.getMainHandItem();
        if (!SporeCompat.isMeleeSporeWeapon(weapon)) {
            return;
        }
        LivingEntity target = event.getEntity();
        SporeCompat.applySporeWeaponEffects(weapon, target, golem);
    }
}
