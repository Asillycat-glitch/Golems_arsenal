package a_silly_cat.golems_arsenal.defense;

import java.util.UUID;

/**
 * 功能侧调用防御侧的门面（2026-12-10）。
 *
 * <p>实现类 {@code a_silly_cat.golems_arsenal.defense.DefenseImpl} 只存在于**防御 jar** 里。
 * 正常版加载不到它，{@link #spi()} 返回 null，所有方法走 no-op / 中立值——
 * 于是"正常游玩版本"里不会有任何防御代码被触发。</p>
 */
public final class DefenseApi {

    private static final String IMPL = "a_silly_cat.golems_arsenal.defense.DefenseImpl";

    private static volatile DefenseSpi spi;
    private static volatile boolean looked;

    private DefenseApi() {
    }

    public static boolean available() {
        return spi() != null;
    }

    private static DefenseSpi spi() {
        if (looked) {
            return spi;
        }
        synchronized (DefenseApi.class) {
            if (looked) {
                return spi;
            }
            try {
                Class<?> type = Class.forName(IMPL);
                spi = (DefenseSpi) type.getDeclaredConstructor().newInstance();
            } catch (Throwable ignored) {
                spi = null;
            }
            looked = true;
            return spi;
        }
    }

    public static void install() {
        DefenseSpi s = spi();
        if (s != null) {
            try {
                s.install();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void runInternal(Runnable action) {
        if (action == null) {
            return;
        }
        DefenseSpi s = spi();
        if (s == null) {
            action.run();
            return;
        }
        try {
            s.runInternal(action);
        } catch (Throwable t) {
            action.run();
        }
    }

    public static boolean windowEnabled() {
        DefenseSpi s = spi();
        return s != null && s.windowEnabled();
    }

    public static long windowLastTrigger(UUID id) {
        DefenseSpi s = spi();
        try {
            return s == null ? 0L : s.windowLastTrigger(id);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static void windowRecordTrigger(UUID id, long tick) {
        DefenseSpi s = spi();
        if (s != null) {
            try {
                s.windowRecordTrigger(id, tick);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void windowReject(Object golem, String message) {
        DefenseSpi s = spi();
        if (s != null) {
            try {
                s.windowReject(golem, message);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void noteTimerWrite(Object golem) {
        DefenseSpi s = spi();
        if (s != null) {
            try {
                s.noteTimerWrite(golem);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void trace(String message) {
        DefenseSpi s = spi();
        if (s != null) {
            try {
                s.trace(message);
            } catch (Throwable ignored) {
            }
        }
    }
}
