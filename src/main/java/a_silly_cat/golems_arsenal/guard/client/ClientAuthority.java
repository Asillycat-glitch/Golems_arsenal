package a_silly_cat.golems_arsenal.guard.client;

import net.minecraft.world.entity.Entity;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端的"受保护名单"（只读副本）。
 *
 * <p>服务端每 40 tick 用 {@code ClientboundProtectRosterPacket} 全量推一次；
 * 客户端只做一件事：<b>被 toaru 的 gungnir_death / 原版移除包点名时，先看它在不在名单里</b>。
 * 在名单里且 reason 是 KILLED/DISCARDED → 拒绝这次客户端移除。</p>
 *
 * <p>不在名单里 = 服务端已经不认它活着（真死、回收、跨维度）→ 放行，不会留幽灵。</p>
 */
public final class ClientAuthority {

    private static final Set<UUID> PROTECTED = ConcurrentHashMap.newKeySet();
    private static final AtomicLong REVISIONS = new AtomicLong();
    private static final AtomicLong BLOCKED = new AtomicLong();
    private static volatile int lastSize;

    private ClientAuthority() {
    }

    /** 收到服务端名单（幂等覆盖）。 */
    public static void accept(List<UUID> ids) {
        PROTECTED.clear();
        if (ids != null) {
            PROTECTED.addAll(ids);
        }
        lastSize = PROTECTED.size();
        REVISIONS.incrementAndGet();
    }

    public static boolean isProtected(Entity entity) {
        return entity != null && PROTECTED.contains(entity.getUUID());
    }

    public static boolean isProtected(UUID id) {
        return id != null && PROTECTED.contains(id);
    }

    /** 记一次"被我们拦下的客户端移除"。 */
    public static long noteBlocked() {
        return BLOCKED.incrementAndGet();
    }

    public static void clear() {
        PROTECTED.clear();
        lastSize = 0;
    }

    public static String statusLine() {
        return "clientRoster{size=" + lastSize + " rev=" + REVISIONS.get() + " blocked=" + BLOCKED.get() + "}";
    }
}
