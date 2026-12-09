package a_silly_cat.golems_arsenal.mixin;

import a_silly_cat.golems_arsenal.guard.sanctuary.ReadAuthority;
import dev.xkmc.modulargolems.content.entity.common.GuardedEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 最高风险层：把宿主的血量权威读成账本值（2026-12-10）。
 *
 * <p>宿主所有"我当前多少血"的内部判断都会走 {@code getGuardedDataImpl()}；
 * 把它覆盖成账本值后，攻击者直接写 {@code guardedData} 字段也不会影响结算——
 * 和我们在 {@code getHealth()} 上做的是同一件事，只是覆盖的是宿主的权威方法。</p>
 *
 * <p>前置条件见 {@link ReadAuthority#active()}；不满足时完全不介入。</p>
 */
@Mixin(value = GuardedEntity.class, priority = 2500)
public abstract class GuardedDataReadAuthorityMixin {

    @Inject(method = "getGuardedDataImpl", at = @At("HEAD"), cancellable = true)
    private void ga$readAuthority(CallbackInfoReturnable<Float> cir) {
        try {
            if (!ReadAuthority.active()) {
                return;
            }
            Float value = ReadAuthority.ledgerValue(this);
            if (value != null) {
                cir.setReturnValue(value);
            }
        } catch (Throwable ignored) {
        }
    }
}
