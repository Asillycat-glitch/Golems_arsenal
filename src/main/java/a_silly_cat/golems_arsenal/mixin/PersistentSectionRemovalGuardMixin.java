package a_silly_cat.golems_arsenal.mixin;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import a_silly_cat.golems_arsenal.guard.sanctuary.RemovalGuard;
import a_silly_cat.golems_arsenal.guard.sanctuary.Sanctuary;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A：section manager 终态门（2026-12-01 补，defense 线早有，experiment 缺这一步）。
 *
 * <p>{@code PersistentEntitySectionManager$Callback#onRemove} 是真正把实体从 section /
 * 索引里拿掉的最后一步；它看的是 raw removalReason，不经过 {@code Entity#isRemoved()} 的读侧纠正。
 * 没有这道门时，toaru 在 {@code ServerLevel} tick 里发起的一次移除会让索引被拆掉，
 * 我们只能靠 Watchdog 每秒补回——傀儡这一秒处于"不在索引里"的状态，
 * 表现就是**动作慢一拍**（23:04 那一局 66 次 INDEX-READDED 就是这个循环）。</p>
 *
 * <p>判据：受保护傀儡 + 非正常生命周期 → 取消。回收/跨维度/区块卸载走
 * {@link RemovalGuard#isAllowedLifecycle} 正常放行。</p>
 */
@Mixin(targets = "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback")
public abstract class PersistentSectionRemovalGuardMixin {

    @Shadow
    @Final
    private EntityAccess f_157609_;

    @Inject(method = "m_142472_", at = @At("HEAD"), cancellable = true)
    private void ga$denySectionDestroy(Entity.RemovalReason reason, CallbackInfo ci) {
        if (!(f_157609_ instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        if (golem.level() == null || golem.level().isClientSide) {
            return;
        }
        if (!Sanctuary.protectedGolem(golem)) {
            return;
        }
        if (RemovalGuard.isAllowedLifecycle(golem, reason)) {
            return;
        }
        Golems_arsenal.LOGGER.warn("[Sanctuary] SECTION-DENIED uuid={} reason={} id={}",
                golem.getUUID(), reason, golem.getId());
        ci.cancel();
    }
}
