package sanctuary.agent;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 行为标签（quarantine）：谁的代码动了受保护实体、被门拒了，就给<b>那个方法</b>打标签；
 * 之后它每次被调用都直接返回，不再有机会影响我们。
 *
 * <h2>为什么这不是"针对"</h2>
 * 判据是<b>行为</b>，不是身份：
 * <ul>
 *   <li>标签只由"一次被拒绝的越权操作"产生——没做过这件事的方法，永远不会被标；</li>
 *   <li>键是 {@code 类名#方法名}，来自<b>发生越权的那一帧栈</b>，不来自任何名单；</li>
 *   <li>换一个 mod 照抄同样的写法，第一次尝试就会被打上同样的标签——这正是我们要的"有一就有二"。</li>
 * </ul>
 * 换句话说：我们没有"敌人名单"，只有"已证明会越权的方法名单"。
 *
 * <h2>标签怎么生效</h2>
 * 打完标签立刻对该类做一次 {@code retransformClasses}；{@link SanctuaryTransformer} 在
 * {@code visitMethod} 里看到标签，就把那个方法的整个方法体换成默认返回（{@code neutered}）。
 * 从那以后：
 * <ul>
 *   <li>它再调 {@code setHealth} / {@code remove} / {@code redefineClasses} 也不会执行；</li>
 *   <li>我们不需要预知它用什么写法——第一次踩到任一既有门就够了。</li>
 * </ul>
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>只标"外来 mod"的帧：jdk / 原版 / Forge / 宿主 / <b>我们自己</b>一律跳过；</li>
 *   <li>阈值默认 1 次（{@code -Dsanctuary.quarantine.strikes=N} 可调）；</li>
 *   <li>总开关 {@code -Dsanctuary.quarantine=false} 一次性关掉（排查误伤用）；</li>
 *   <li>native 直调（不经过 Java 栈）打不到标签——那是 DLL 层的事，不在本类承诺内。</li>
 * </ul>
 */
public final class Quarantine {

    /** {@code dottedClass#method} → 被拒次数。 */
    private static final Map<String, Integer> STRIKES = new ConcurrentHashMap<>();
    /** 已达到阈值的方法（真正生效的标签）。 */
    private static final Set<String> TAGGED = ConcurrentHashMap.newKeySet();
    /** 含已标签方法的类（点分名）；transformer 用它决定要不要进来做空方法体。 */
    private static final Set<String> TAGGED_CLASSES = ConcurrentHashMap.newKeySet();
    /** 因为标签被换成空方法体的方法数（transformer 侧计数）。 */
    private static final AtomicLong NEUTERED = new AtomicLong();
    private static final AtomicLong STRIKE_TOTAL = new AtomicLong();

    private static volatile Instrumentation instrumentation;
    /** 链头抢占动作由 agent 主类注入（bootstrap 层看不到 TransformerPriority）。 */
    private static volatile Runnable chainPinner;
    private static volatile int threshold =
            Integer.getInteger("sanctuary.quarantine.strikes", 1);
    private static volatile boolean enabled =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.quarantine", "true"));
    /** 每次最多给几帧打标签，避免一次拒绝把整条调用链都标掉。 */
    private static final int MAX_FRAMES = 3;

    private Quarantine() {
    }

    public static void bind(Instrumentation inst, Runnable pinner) {
        instrumentation = inst;
        chainPinner = pinner;
    }

    /**
     * 2026-11-27（P1）：Java 侧改不动的类，交给 JVMTI。
     *
     * <p>实测：AV 的类被 native 定义 / 不是 modifiable，{@code retransformClasses} 不生效
     * （{@code tagged=3 neutered=0}）。这里注入两个动作：</p>
     * <ul>
     *   <li>{@code neuter}：把类字节过一遍我们的 transformer，生成"空方法体"版本；</li>
     *   <li>{@code redefine}：直接调 DLL 的 JVMTI {@code RedefineClasses}。</li>
     * </ul>
     * 两个都由 agent 主类注入 —— bootstrap 层看不见 agent/mod 的类。
     */
    public interface Neuterer {
        byte[] neuter(Class<?> type);
    }

    public interface NativeRedefiner {
        int redefine(String dottedName, byte[] bytes);
    }

    private static volatile Neuterer neuterer;
    private static volatile NativeRedefiner nativeRedefiner;

    public static void bindNative(Neuterer n, NativeRedefiner r) {
        neuterer = n;
        nativeRedefiner = r;
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /**
     * 记一次越权：给当前栈上"外来 mod"的最近几帧各记一次 strike。
     *
     * @param reason 触发原因（只进日志，不参与判定）
     */
    public static void strike(String reason) {
        if (!enabled) {
            return;
        }
        List<String> keys;
        try {
            keys = candidates();
        } catch (Throwable t) {
            return;
        }
        if (keys.isEmpty()) {
            return;
        }
        STRIKE_TOTAL.incrementAndGet();
        for (String key : keys) {
            int hits = STRIKES.merge(key, 1, Integer::sum);
            if (hits >= threshold && TAGGED.add(key)) {
                int hash = key.indexOf('#');
                if (hash > 0) {
                    TAGGED_CLASSES.add(key.substring(0, hash));
                }
                GuardRuntime.logNow("[SanctuaryAgent] QUARANTINE " + key
                        + " reason=" + reason + " strikes=" + hits);
                reapply(key);
            }
        }
    }

    /** 当前栈上最靠近门、且属于"外来 mod"的若干帧（只取同一个包，避免误伤调用链上的第三方）。 */
    private static List<String> candidates() {
        StackTraceElement[] stack = new StackTraceElement[0];
        try {
            stack = new Throwable().getStackTrace();
        } catch (Throwable ignored) {
            return List.of();
        }
        List<String> out = new ArrayList<>(MAX_FRAMES);
        String firstPackage = null;
        for (StackTraceElement frame : stack) {
            String owner = frame.getClassName();
            if (isNeutral(owner)) {
                continue;
            }
            int dot = owner.lastIndexOf('.');
            String pkg = dot < 0 ? "" : owner.substring(0, dot);
            if (firstPackage == null) {
                firstPackage = pkg;
            } else if (!firstPackage.equals(pkg)) {
                // 只标"出事那一家的代码"：跨包的调用者（事件总线、通用工具、别的 mod）不背锅。
                break;
            }
            String key = owner + "#" + frame.getMethodName();
            if (!out.contains(key)) {
                out.add(key);
            }
            if (out.size() >= MAX_FRAMES) {
                break;
            }
        }
        return out;
    }

    /**
     * 这些帧不打标签：JDK / 原版 / Forge / Mixin / 宿主 / 我们自己 / 测试台。
     *
     * <p>注意这里排除 {@code a_silly_cat.golems_arsenal.} 整包（含 {@code attack/}）：
     * 攻击样本是"自己人"跑在你自己的进程里，给它打标签会掩盖真实结论。</p>
     */
    private static boolean isNeutral(String dotted) {
        return dotted.startsWith("java.") || dotted.startsWith("javax.")
                || dotted.startsWith("jdk.") || dotted.startsWith("sun.")
                || dotted.startsWith("com.sun.") || dotted.startsWith("net.minecraft.")
                || dotted.startsWith("net.minecraftforge.") || dotted.startsWith("com.mojang.")
                || dotted.startsWith("org.spongepowered.") || dotted.startsWith("org.objectweb.asm.")
                || dotted.startsWith("dev.xkmc.modulargolems.") || dotted.startsWith("dev.xkmc.l2")
                || dotted.startsWith("sanctuary.")
                || dotted.startsWith("a_silly_cat.golems_arsenal.");
    }

    /** 标签是否命中（internal name 或点分名都收）。 */
    public static boolean isTagged(String owner, String method) {
        if (!enabled || TAGGED.isEmpty() || owner == null || method == null) {
            return false;
        }
        return TAGGED.contains(owner.replace('/', '.') + "#" + method);
    }

    /** 这个类里有没有已标签方法（internal name 或点分名都收）。 */
    public static boolean isTaggedClass(String owner) {
        if (!enabled || TAGGED_CLASSES.isEmpty() || owner == null) {
            return false;
        }
        return TAGGED_CLASSES.contains(owner.replace('/', '.'));
    }

    /** 打完标签立刻重打这个类，让空方法体立刻生效；Java 改不动就走 JVMTI。 */
    private static void reapply(String key) {
        int hash = key.indexOf('#');
        if (hash <= 0) {
            return;
        }
        String dotted = key.substring(0, hash);
        Instrumentation inst = instrumentation;
        Class<?> target = null;
        if (inst != null) {
            try {
                for (Class<?> type : inst.getAllLoadedClasses()) {
                    if (type.getName().equals(dotted)) {
                        target = type;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (target != null && inst != null) {
            // 2026-11-27（热修三）：优先 JVMTI redefine —— retransform 会触发 AV 的 TailGuard burst，
            // 和类定义叠加会死锁。redefine 不跑 transformer，也就不会触发它。
            Neuterer n = neuterer;
            NativeRedefiner r = nativeRedefiner;
            if (n != null && r != null) {
                try {
                    byte[] bytes = n.neuter(target);
                    if (bytes != null) {
                        int rc = r.redefine(dotted, bytes);
                        GuardRuntime.logNow("[SanctuaryAgent] QUARANTINE-NATIVE-REDEFINE "
                                + dotted + " rc=" + rc);
                        if (rc == 0) {
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                if (inst.isModifiableClass(target)) {
                    GoodFaithRetransform.run(inst, target);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        forceNative(dotted);
    }

    /** P1 兜底：Java 侧不可 modify / 找不到类时，直接 JVMTI redefine。 */
    private static void forceNative(String dotted) {
        Neuterer n = neuterer;
        NativeRedefiner r = nativeRedefiner;
        if (n == null || r == null) {
            return;
        }
        try {
            Class<?> type = null;
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            try {
                type = Class.forName(dotted, false, loader);
            } catch (Throwable ignored) {
            }
            if (type == null) {
                GuardRuntime.log("[SanctuaryAgent] QUARANTINE-NATIVE-SKIP " + dotted + " (class not resolvable)");
                return;
            }
            byte[] bytes = n.neuter(type);
            if (bytes == null) {
                GuardRuntime.log("[SanctuaryAgent] QUARANTINE-NATIVE-SKIP " + dotted + " (no bytes)");
                return;
            }
            int rc = r.redefine(dotted, bytes);
            GuardRuntime.logNow("[SanctuaryAgent] QUARANTINE-NATIVE-REDEFINE " + dotted + " rc=" + rc);
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] QUARANTINE-NATIVE-FAILED " + dotted + ": " + t);
        }
    }

    public static long neutered() {
        return NEUTERED.get();
    }

    public static long strikes() {
        return STRIKE_TOTAL.get();
    }

    public static int taggedCount() {
        return TAGGED.size();
    }

    public static String statusLine() {
        StringBuilder sb = new StringBuilder("[SanctuaryAgent] quarantine=")
                .append(enabled ? "on" : "off")
                .append(" strikes=").append(STRIKE_TOTAL.get())
                .append(" tagged=").append(TAGGED.size())
                .append(" neutered=").append(NEUTERED.get())
                .append(" threshold=").append(threshold);
        if (!TAGGED.isEmpty()) {
            sb.append(" keys=");
            int n = 0;
            for (String key : TAGGED) {
                if (n++ > 0) {
                    sb.append(',');
                }
                sb.append(key);
                if (n >= 6) {
                    sb.append(",…");
                    break;
                }
            }
        }
        return sb.toString();
    }

    /** transformer 侧：方法体已被换成默认返回时计数。 */
    static void countNeutered() {
        NEUTERED.incrementAndGet();
    }

    /**
     * 重打入口：和 {@code SanctuaryAgent.retransform} 保持同一套保护（先抢链头），
     * 但不引用 agent 主类，避免 bootstrap 层的类互相拉扯。
     */
    private static final class GoodFaithRetransform {
        static void run(Instrumentation inst, Class<?> type) {
            Runnable pinner = chainPinner;
            if (pinner != null) {
                try {
                    pinner.run();
                } catch (Throwable ignored) {
                }
            }
            try {
                inst.retransformClasses(type);
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] QUARANTINE-RETRANSFORM-FAILED "
                        + type.getName() + ": " + t);
            }
        }
    }
}
