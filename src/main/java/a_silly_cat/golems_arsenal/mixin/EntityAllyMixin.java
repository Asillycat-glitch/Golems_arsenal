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
 * <p><b>2026-12-01 修正（关键）</b>：注入点必须在<b>运行时真正被调用的那个类</b>上。
 * {@code isAlliedTo} 声明在 {@code Entity}，但 {@code AbstractGolemEntity} <b>覆写了它</b>
 * （{@code m_7307_}），所以 {@code target.isAlliedTo(caster)} 是虚分派到子类，
 * 注在 {@code Entity} 上的 HEAD 根本不会执行 —— 实测 toaru 的 {@code strike}
 * 仍然是 {@code INCOMPLETE}（没被拒）。现在改成注在声明覆写的
 * {@link AbstractGolemEntity} 上，refmap 同步改到该 owner。</p>
 *
 * <p>熔断：{@code -Dsanctuary.allyjudge=false}。</p>
 */
@Mixin(AbstractGolemEntity.class)
public abstract class EntityAllyMixin {

    /** 配置文件优先（测试规则不允许用启动参数），系统属性留作临时开关。 */
    private static boolean enabled() {
        if ("false".equalsIgnoreCase(System.getProperty("sanctuary.allyjudge", "true"))) {
            return false;
        }
        try {
            return a_silly_cat.golems_arsenal.Config.ALLY_JUDGE.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Inject(method = "isAlliedTo", at = @At("HEAD"), cancellable = true)
    private void ga$allyToPlayers(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if (!enabled() || !(other instanceof Player)) {
            return;
        }
        try {
            AbstractGolemEntity<?, ?> golem = (AbstractGolemEntity<?, ?>) (Object) this;
            if (Sanctuary.protectedGolem(golem)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable ignored) {
            // 早期初始化阶段可能还没有世界/配置：保持原版行为
        }
    }
}
