package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.Config;
import a_silly_cat.golems_arsenal.Golems_arsenal;

/**
 * 伤害链路追踪（2026-12-04）。
 *
 * <p>“伤害被静默吞掉”是这套防御最难查的一类问题：每一层都可能提前 return，
 * 而正常路径不打日志。打开 {@code sanctuary.hurt_trace} 后，会在
 * 攻击事件 / 写血门 / 账本三处各打一行，直接看出是哪一层把这次伤害吞了。</p>
 *
 * <p>默认关闭；只在排查时开，日志量按每次受击 3 行。</p>
 */
public final class HurtTrace {

    private static volatile Boolean enabled;

    private HurtTrace() {
    }

    public static boolean on() {
        Boolean cached = enabled;
        if (cached != null) {
            return cached;
        }
        boolean value;
        try {
            value = Config.SANCTUARY_HURT_TRACE.get();
        } catch (Throwable ignored) {
            value = false;
        }
        enabled = value;
        return value;
    }

    public static void log(String message) {
        if (on()) {
            Golems_arsenal.LOGGER.info("[HURT-TRACE] {}", message);
        }
    }
}
