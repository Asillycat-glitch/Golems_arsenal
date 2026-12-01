package a_silly_cat.golems_arsenal.mixin;

import a_silly_cat.golems_arsenal.guard.client.ClientAuthority;
import a_silly_cat.golems_arsenal.guard.sanctuary.RemovalGuard;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * "它还在不在"的读侧权威 + 移除第二步（{@code onRemovedFromWorld}）。
 *
 * <p>2026-12-01 修正：客户端分支只对 <b>KILLED</b> 生效。
 * 之前对所有受保护实体无条件撒谎/取消，结果回收手杖（{@code discard() → DISCARDED}）
 * 也被拦下：客户端实体留在原地（模型残留），重新放出来又和旧实体叠在一起（隐身）。
 * toaru 的 {@code gungnir_death} 走的是 {@code removeEntity(..., KILLED)}，拦这一种就够。</p>
 */
@Mixin(value = Entity.class, priority = 2000)
public abstract class EntityIsRemovedGuardMixin {

    @Inject(method = "isRemoved", at = @At("HEAD"), cancellable = true)
    private void ga$guardIsRemoved(CallbackInfoReturnable<Boolean> cir) {
        Entity entity = (Entity) (Object) this;
        if (entity.level() != null && entity.level().isClientSide) {
            if (ClientAuthority.isProtected(entity)
                    && RemovalGuard.rawRemovalReason(entity) == Entity.RemovalReason.KILLED) {
                cir.setReturnValue(false);
            }
            return;
        }
        if (RemovalGuard.ledgerAlive(entity)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getRemovalReason", at = @At("HEAD"), cancellable = true)
    private void ga$guardRemovalReason(CallbackInfoReturnable<Entity.RemovalReason> cir) {
        Entity entity = (Entity) (Object) this;
        if (entity.level() != null && entity.level().isClientSide) {
            if (ClientAuthority.isProtected(entity)
                    && RemovalGuard.rawRemovalReason(entity) == Entity.RemovalReason.KILLED) {
                cir.setReturnValue(null);
            }
            return;
        }
        if (RemovalGuard.ledgerAlive(entity)) {
            cir.setReturnValue(null);
        }
    }
}
