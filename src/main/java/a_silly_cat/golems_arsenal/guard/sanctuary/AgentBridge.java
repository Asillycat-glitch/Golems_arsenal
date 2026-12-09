package a_silly_cat.golems_arsenal.guard.sanctuary;

import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * agent 与 mod 之间的单向桥。
 *
 * <p>agent 运行在 bootstrap 层，碰不到 Minecraft 类，所以它只把"被拒绝的目标 + 站点"传回来，
 * 由这里（mod 类加载器）决定给谁塞那张纸。</p>
 */
public final class AgentBridge {

    private AgentBridge() {
    }

    /** agent 每次 DENIED 调一次；签名必须保持 (Object, String)，agent 侧是反射调用。 */
    public static void onDenied(Object target, String site) {
        try {
            if (!(target instanceof AbstractGolemEntity<?, ?> golem)) {
                return;
            }
            if (!(golem.level() instanceof ServerLevel level) || golem.getOwnerUUID() == null) {
                return;
            }
            ServerPlayer owner = level.getServer().getPlayerList().getPlayer(golem.getOwnerUUID());
            SanctuaryTaunt.give(owner);
        } catch (Throwable ignored) {
        }
    }
    /** 把受保护实体的 UUID 推给 agent（agent 侧只存 UUID，用于清扫外来墓碑表）。 */
    public static void onProtected(java.util.UUID id) {
        if (id == null) {
            return;
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            runtime.getMethod("protect", java.util.UUID.class).invoke(null, id);
        } catch (Throwable ignored) {
            // agent 没挂：什么也不做
        }
    }

    /**
     * 2026-11-12：mod 层活体身份轮换后同步 agent。
     *
     * <p>agent 的 {@code PROTECTED} / {@code EXEMPT} 是按 UUID 查的；不同步的话，
     * 轮换后的新 UUID 不属于任何门，agent 字段门/方法调用门会突然放行。</p>
     */
    public static void onIdentityRotated(java.util.UUID oldId, java.util.UUID freshId) {
        if (oldId == null || freshId == null || oldId.equals(freshId)) {
            return;
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            runtime.getMethod("adoptIdentity", java.util.UUID.class, java.util.UUID.class)
                    .invoke(null, oldId, freshId);
        } catch (Throwable ignored) {
            // agent 没挂：mod 自己的 IdentityGuard 已经迁移完
        }
    }

    /** 给 {@code /ga guard identity} 用：agent 当前保护/假死计数；没挂返回 off。 */
    /** 2026-12-01：直写门当前登记了多少个"受保护血格"（诊断用）。 */
    public static String dataItemCount() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object n = runtime.getMethod("protectedDataItemCount").invoke(null);
            return n instanceof Number num ? String.valueOf(num.intValue()) : "?";
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** 2026-12-01：卡死取证心跳（每个 server tick 一次）。 */
    /** 2026-12-09：缓存 Method —— 之前每 tick 都 Class.forName + getMethod + invoke。 */
    private static volatile java.lang.reflect.Method HEARTBEAT;

    /** 2026-12-10：agent + native + 字段门都就绪 —— 最高风险层的前置条件。 */
    public static boolean agentReady() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object nativeOn = runtime.getMethod("nativeOn").invoke(null);
            Object gate = runtime.getMethod("gateApplied").invoke(null);
            return Boolean.TRUE.equals(nativeOn) && Boolean.TRUE.equals(gate);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void heartbeat() {
        try {
            java.lang.reflect.Method m = HEARTBEAT;
            if (m == null) {
                m = Class.forName("sanctuary.agent.GuardRuntime").getMethod("noteServerTick");
                HEARTBEAT = m;
            }
            m.invoke(null);
        } catch (Throwable ignored) {
        }
    }

    /** 2026-12-04：批准一次正常伤害后，给血格开一个短写窗口（agent 侧 200ms）。 */
    public static void allowHealthWrite(Object item) {
        if (item == null) {
            return;
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            runtime.getMethod("allowWrite", Object.class, long.class).invoke(null, item, 200L);
        } catch (Throwable ignored) {
        }
    }

    /** 2026-12-01：直写门拦下了多少次"把血量写低"。 */
    public static String dataItemDenied() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object n = runtime.getMethod("dataItemDenied").invoke(null);
            return n instanceof Number num ? String.valueOf(num.longValue()) : "?";
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** 2026-12-01：把受保护傀儡的血格 DataItem 登记给 agent 的直写门（只登记 → 只有它会拦）。 */
    public static void protectDataItem(Object item) {
        if (item == null) {
            return;
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            runtime.getMethod("protectDataItem", Object.class).invoke(null, item);
        } catch (Throwable ignored) {
        }
    }

    /** 2026-12-01：实体离开世界时注销，避免身份集增长。 */
    public static void forgetDataItem(Object item) {
        if (item == null) {
            return;
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            runtime.getMethod("forgetDataItem", Object.class).invoke(null, item);
        } catch (Throwable ignored) {
        }
    }

    public static String agentStatusLine() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object ids = runtime.getMethod("protectedIds").invoke(null);
            int protectedCount = ids instanceof java.util.Set<?> set ? set.size() : -1;
            Object fake = runtime.getMethod("fakeDeadCount").invoke(null);
            int fakeCount = fake instanceof Number n ? n.intValue() : -1;
            return "agentProtected=" + protectedCount + " agentFakeDead=" + fakeCount;
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /**
     * 2026-12-01：native（JNI 表门 / JVMTI 表门）状态。
     *
     * <p>来源是 bootstrap 层 {@code GuardRuntime.nativeDiag()} —— agent jar 里的
     * {@code NativeLoader} 把 DLL 自报的计数推进那里，mod 的 classloader 才读得到。
     * 若 agent 可见，先触发一次刷新；不可见就显示安装时的快照。</p>
     */
    public static String nativeStatusLine() {
        try {
            Class<?> loader = Class.forName("sanctuary.agent.NativeLoader");
            loader.getMethod("publishDiag").invoke(null);
        } catch (Throwable ignored) {
            // 正常：mod 的 classloader 看不到 agent jar；用 GuardRuntime 的快照。
        }
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("nativeDiag").invoke(null);
            return String.valueOf(value);
        } catch (Throwable ignored) {
            return "native=off";
        }
    }
}