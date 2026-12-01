package sanctuary.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 让我们的 {@link ClassFileTransformer} 保持在链头（index 0）。
 *
 * <h2>为什么需要</h2>
 * HotSpot 的 {@code sun.instrument.TransformerManager.transform} 是这样遍历的：
 *
 * <pre>
 * for (int i = mTransformerCount - 1; i &gt;= 0; i--) { ... transform(...) ... }
 * </pre>
 *
 * <b>逆序</b>调用，且<b>最后一个返回非 null 的字节数组生效</b>。
 * 所以 index 0 的那个 transformer 最后执行、最后返回 —— 它说了算。
 *
 * <p>{@code Instrumentation.addTransformer} 只能把 transformer 追加到末尾，
 * 而我们是运行时 attach、注册得晚 → 落在末尾 → 最先执行 → 被后来者覆盖。
 * 这就是"同一个方法被两家改、我们偶尔生效"的机制。</p>
 *
 * <h2>怎么做的</h2>
 * 反射（Unsafe 读字段，绕开 java.instrument 的模块封装）拿到
 * {@code InstrumentationImpl.mRetransfomableTransformerManager}，
 * 再拿它的 {@code mTransformerList} 数组，找到 {@code mTransformer == ours} 的那个元素，
 * 与数组首元素<b>交换位置</b>。
 *
 * <p>只交换引用，不 new {@code TransformerInfo}（它的构造器是包私有的），
 * 不改长度、不改 {@code mIsRetransformable}。</p>
 *
 * <h2>不针对谁</h2>
 * 全程只认"哪个元素包装的是我们自己持有的那个 transformer 引用" ——
 * 不含任何对方的类名、包名、modId。谁在跟我们抢都一样处理。
 *
 * <h2>失败即降级</h2>
 * 任何一步拿不到就让 {@link #disabled} 置位并记录原因，之后永久跳过。
 * 保证这个机制<b>永远不会</b>让 agent 崩掉。
 */
final class TransformerPriority {

    private static volatile Instrumentation instrumentation;
    private static volatile ClassFileTransformer ours;
    private static volatile boolean disabled;
    private static volatile String disabledReason;
    private static final AtomicLong PINS = new AtomicLong();
    private static final AtomicLong FAILURES = new AtomicLong();
    private static volatile int lastIndex = -1;

    private TransformerPriority() {
    }

    /** 绑定一次即可；之后每次 retransform 前调用 {@link #pinToHead()}。 */
    static void bind(Instrumentation inst, ClassFileTransformer transformer) {
        instrumentation = inst;
        ours = transformer;
    }

    /**
     * 把我们移到 index 0。
     *
     * @return true 表示"我们现在在头部"（本来就是也算）；false 表示没做到（已降级或异常）
     */
    static boolean pinToHead() {
        if (disabled) {
            return false;
        }
        Instrumentation inst = instrumentation;
        ClassFileTransformer transformer = ours;
        if (inst == null || transformer == null) {
            return false;
        }
        try {
            Object manager = readField(inst, "mRetransfomableTransformerManager");
            if (manager == null) {
                manager = readField(inst, "mTransformerManager");
            }
            if (manager == null) {
                fail("no transformer manager");
                return false;
            }
            Object raw = readField(manager, "mTransformerList");
            if (!(raw instanceof Object[] list)) {
                fail("mTransformerList is not an array");
                return false;
            }
            int found = -1;
            for (int i = 0; i < list.length; i++) {
                Object info = list[i];
                if (info == null) {
                    continue;
                }
                if (readField(info, "mTransformer") == transformer) {
                    found = i;
                    break;
                }
            }
            if (found < 0) {
                fail("our transformer not present in chain");
                return false;
            }
            lastIndex = found;
            if (found == 0) {
                PINS.incrementAndGet();
                return true;
            }
            Object head = list[0];
            list[0] = list[found];
            list[found] = head;
            lastIndex = 0;
            PINS.incrementAndGet();
            return true;
        } catch (Throwable t) {
            fail(t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        }
    }

    /** 当前我们处在链上的哪个位置（-1 表示未知/不在）。 */
    static int lastIndex() {
        return lastIndex;
    }

    static String statusLine() {
        if (disabled) {
            return "priority=OFF (" + disabledReason + ")";
        }
        return "priority=" + (ours == null ? "unbound" : "armed")
                + " index=" + lastIndex
                + " pins=" + PINS.get()
                + " failures=" + FAILURES.get();
    }

    private static void fail(String reason) {
        long n = FAILURES.incrementAndGet();
        if (n >= 3) {
            disabled = true;
            disabledReason = reason;
            GuardRuntime.log("transformer-priority DISABLED after " + n + " failures: " + reason);
        } else {
            GuardRuntime.log("transformer-priority failure(" + n + "): " + reason);
        }
    }

    /* ---------------------------------------------------------------- 字段读取 */

    private static volatile Object unsafe;
    private static volatile java.lang.reflect.Method objectFieldOffset;
    private static volatile java.lang.reflect.Method getObject;

    /**
     * 用 Unsafe 读实例字段。
     *
     * <p>为什么不用 {@code Field.setAccessible}：{@code sun.instrument} 这个包在 JDK 17 没有
     * open 给 unnamed module，{@code setAccessible(true)} 会抛 {@code InaccessibleObjectException}。
     * {@code Unsafe.objectFieldOffset} 不受模块封装限制。</p>
     */
    private static Object readField(Object target, String name) {
        if (target == null) {
            return null;
        }
        Field f = findField(target.getClass(), name);
        if (f == null) {
            return null;
        }
        try {
            initUnsafe();
            Object u = unsafe;
            if (u == null) {
                // Unsafe 拿不到就退回普通反射（可能失败，但不影响主流程）
                f.setAccessible(true);
                return f.get(target);
            }
            long off = (Long) objectFieldOffset.invoke(u, f);
            return getObject.invoke(u, target, off);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void initUnsafe() throws Exception {
        if (unsafe != null) {
            return;
        }
        synchronized (TransformerPriority.class) {
            if (unsafe != null) {
                return;
            }
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object u = f.get(null);
            objectFieldOffset = uc.getMethod("objectFieldOffset", Field.class);
            getObject = uc.getMethod("getObject", Object.class, long.class);
            unsafe = u;
        }
    }
}
