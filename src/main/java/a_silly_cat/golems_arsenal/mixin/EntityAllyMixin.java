package a_silly_cat.golems_arsenal.mixin;

import a_silly_cat.golems_arsenal.guard.sanctuary.Sanctuary;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 判定劫持：把"敌我判定"这一个原版谓词钉成对我们有利的返回值。
 *
 * <p>规则（不认任何 mod 名）：受保护傀儡对所有玩家 {@code isAlliedTo → true}。
 * 凡是以 {@code Entity#isAlliedTo} 作为"能不能把它当目标"依据的第三方逻辑，
 * 都会自动得到 false，于是"选目标"这一步走不到我们身上。</p>
 *
 * <p><b>为什么挂在 {@link Entity} 上</b>：{@code isAlliedTo} 声明在 {@code Entity}，
 * {@code GuardedEntity} 只是继承。Mixin 的 {@code @Inject} 只在<b>目标类自身</b>找方法，
 * 不会往父类回溯 —— 2026-12-01 两次启动崩溃都是这个原因
 * （先写成 {@code @Mixin(GuardedEntity)} 就报 "could not find any targets"）。
 * 所以这里把注入点放在声明类上，再用 {@code instanceof} + 受保护判定把影响面收窄。</p>
 *
 * <p>熔断：{@code -Dsanctuary.allyjudge=false}。</p>
 */
@Mixin(Entity.class)
public abstract class EntityAllyMixin {

    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.allyjudge", "true"));

    @Inject(method = "isAlliedTo", at = @At("HEAD"), cancellable = true)
    private void ga$allyToPlayers(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if (!ENABLED || !(other instanceof Player)) {
            return;
        }
        try {
            if ((Object) this instanceof AbstractGolemEntity<?, ?> golem
                    && Sanctuary.protectedGolem(golem)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable ignored) {
            // 早期初始化阶段可能还没有世界/配置：保持原版行为
        }
    }
}
