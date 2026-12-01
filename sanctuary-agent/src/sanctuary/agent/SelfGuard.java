package sanctuary.agent;

import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自保层：把<b>我们自己</b>的类字节钉住，让外部 redefine / retransform 改不掉。
 *
 * <h2>为什么需要它</h2>
 * 对手（以及任何照抄它写法的 mod）拆防御的标准三步是：
 * <ol>
 *   <li>{@code Instrumentation#redefineClasses} 把我们的门整段换掉；</li>
 *   <li>或者用 native hook 直接走 {@code redefineClasses0}，绕过所有 Java 门；</li>
 *   <li>再把我们的 transformer 从链上摘掉 / 压到链尾。</li>
 * </ol>
 * 这三步都不需要知道我们拦了什么——它们只针对"防御本身"。所以防"某一种攻击"没有意义，
 * 要防的是"防御被替换"这个动作。
 *
 * <h2>判据只有一条</h2>
 * <b>这个类是不是我们自己的（包前缀）</b>。没有对手名单，没有情报依赖：
 * 谁来改、用什么改，处理完全一样。
 *
 * <h2>机制</h2>
 * <ul>
 *   <li>首次加载：记录原始字节 + SHA-256（{@link #PINNED}）；</li>
 *   <li>之后任何一次 retransform：如果送进来的字节和钉住的不一样，<b>把钉住的字节还回去</b>
 *       → JVM 应用的是我们的版本，对方的改写被覆盖；</li>
 *   <li>{@link #tick(Instrumentation)} 每 30 秒主动对关键类做一次 retransform，
 *       把"对方用 redefine 改完就没人再碰"的静默改写也逼出来；</li>
 *   <li>顺带调用 {@link TransformerPriority#pinToHead()}，保证链头还是我们。</li>
 * </ul>
 *
 * <p><b>边界</b>：{@code redefineClasses} 按规范不触发 transformer，所以"改写发生的那一刻"
 * 我们看不见；我们能保证的是<b>下一次 retransform 就会还原</b>。要缩短这个窗口，只能靠
 * native 侧（JVMTI）或更短的探针间隔，不在本类职责内。</p>
 *
 * <p>只钉 {@code sanctuary/agent/} 与 {@code a_silly_cat/golems_arsenal/guard/}：
 * <b>不钉 mixin 包</b>——Mixin 自己会在 retransform 阶段重写目标类，钉住会和它打架。</p>
 */
public final class SelfGuard {

    /** 我们认为"属于自己的"包前缀（internal name，斜杠形式）。 */
    private static final String[] OWN_PREFIXES = {
            "sanctuary/agent/",
            "a_silly_cat/golems_arsenal/guard/",
            // C3（2026-12-01）：决策类不止在 guard/ 下。
            // DamageAdmission 是"写入口准入"的唯一实现，改掉它等于把所有写门关掉。
            "a_silly_cat/golems_arsenal/compat/artifact/",
            // mixin 包：Mixin 改写的是"目标类"，不改写我们自己的 mixin 类；
            // 把它们一起钉住，堵住"redefine 我们的 mixin 让它注入空逻辑"这条路。
            "a_silly_cat/golems_arsenal/mixin/",
    };

    /**
     * 主动探针：每轮 {@link #tick} 对已加载的这几个类 retransform 一次。
     *
     * <p><b>2026-11-27 修正</b>：原来这里还包含 {@code sanctuary/agent/*}（bootstrap 层）。
     * 实测在模型加载阶段，render 线程会大量 defineHiddenClass（lambda）；
     * 我们每 3 秒 retransform 一次 bootstrap 类会和类定义路径抢锁，
     * 叠加 AV 的 {@code JVM_DefineClass} native hook 后直接卡死
     * （thread dump：render 线程停在 {@code ClassLoader.defineClass0}，CPU 不再增长）。</p>
     *
     * <p>现在只探 mod 侧守卫类：它们由 mod 类加载器加载，retransform 不碰 bootstrap 锁。
     * agent 自己的类仍有"被 retransform 就还原"的保护，只是不再主动周期性重打。</p>
     */
    private static final String[] PROBES = {
            "a_silly_cat/golems_arsenal/guard/sanctuary/Anchor",
            "a_silly_cat/golems_arsenal/guard/sanctuary/Sanctuary",
            "a_silly_cat/golems_arsenal/guard/sanctuary/RemovalGuard",
            "a_silly_cat/golems_arsenal/guard/sanctuary/HealthLedger",
            "a_silly_cat/golems_arsenal/guard/sanctuary/IndexGuard",
            "a_silly_cat/golems_arsenal/guard/sanctuary/DataWriteGuard",
    };

    private static final Map<String, byte[]> PINNED = new ConcurrentHashMap<>();
    private static final Map<String, String> HASHES = new ConcurrentHashMap<>();
    private static final AtomicLong RESTORED = new AtomicLong();
    private static final AtomicLong REWRITES = new AtomicLong();
    private static final AtomicLong CHECKS = new AtomicLong();
    private static final AtomicLong LAST_REPORT = new AtomicLong();
    private static final Set<String> DEFERRED = ConcurrentHashMap.newKeySet();

    /*
     * 2026-11-27（热修二）：还原改成"标脏 + 独立线程修复"。
     *
     * 卡死现场：render 线程在 ClassLoader.defineClass1 里进 AV 的 MasterTransformer，
     * 再进 nativeAddTrackedClass 出不来；server 线程在 defineClass0 等同一把类加载锁。
     * 根因是"当场还手"会让 AV 立刻重新标脏、再次 retransform，在持锁栈上形成循环。
     *
     * 现在外部线程只登记（DIRTY）+ 贴标签；repairTick() 在独立线程里每 200ms 修一个类。
     */
    private static final ThreadLocal<Boolean> REPAIRING = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final Set<String> DIRTY = ConcurrentHashMap.newKeySet();

    private static volatile boolean enabled =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.selfpin", "true"));

    private SelfGuard() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /** internal name 去掉 {@code .class} 后是否属于我们自己。 */
    public static boolean isOwn(String internalName) {
        if (internalName == null) {
            return false;
        }
        for (String prefix : OWN_PREFIXES) {
            if (internalName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在 {@code SanctuaryTransformer#transform} 的第一行调用。
     *
     * @return 非 null 时，调用方必须把它当作本次 transform 的结果返回（即"还回钉住的字节"）
     */
    public static byte[] intercept(String internalName, Class<?> classBeingRedefined, byte[] bytes) {
        if (!enabled || bytes == null || !isOwn(internalName)) {
            return null;
        }
        if (classBeingRedefined == null) {
            // 首次加载：只登记，不改。
            pin(internalName, bytes);
            return null;
        }
        byte[] pinned = PINNED.get(internalName);
        if (pinned == null) {
            pin(internalName, bytes);
            return null;
        }
        if (Arrays.equals(pinned, bytes)) {
            DIRTY.remove(internalName);
            return null;
        }
        // 加载期不还手：AV 的 HiddenClassDefeater 正在对所有类做 retrofit，
        // 我们一还手它就重试，render 线程会卡死在 nativeRetransformClasses 里。
        if (!GuardRuntime.selfPinArmed()) {
            if (DEFERRED.add(internalName)) {
                GuardRuntime.log("[SanctuaryAgent] SELF-DEFERRED " + internalName
                        + " (waiting for world-ready arm)");
            }
            return null;
        }
        REWRITES.incrementAndGet();

        /*
         * 2026-11-27 热修二：不在"类定义/重定义"的临界区里还手。
         *
         * 卡死现场：render 线程在 ClassLoader.defineClass1 里进 AV 的 MasterTransformer，
         * 再进 nativeAddTrackedClass 出不来；server 线程在 defineClass0 等同一把锁。
         * 根因是我们"当场把字节还回去"会让 AV 立刻重新标脏、再次 retransform，
         * 在持有类加载锁的栈上形成循环。
         *
         * 现在：外部线程只登记 + 贴标签（这两件事不碰锁），还原交给 repairTick()
         * 在独立线程里、每 200ms 修一个类。修复仍然会发生、日志仍然会打，
         * 只是不再从定义线程的临界区里发起。
         */
        if (!Boolean.TRUE.equals(REPAIRING.get())) {
            if (DIRTY.add(internalName)) {
                GuardRuntime.logNow("[SanctuaryAgent] SELF-DIRTY " + internalName
                        + " incoming=" + bytes.length + "B/" + hash(bytes));
            }
            Quarantine.strike("self-restore:" + internalName);
            return null;
        }

        // 我们自己的修复线程：这次还手是安全的（不在类定义锁里）。
        RESTORED.incrementAndGet();
        DIRTY.remove(internalName);
        GuardRuntime.logNow("[SanctuaryAgent] SELF-RESTORED " + internalName
                + " incoming=" + bytes.length + "B/" + hash(bytes)
                + " pinned=" + pinned.length + "B/" + HASHES.get(internalName));
        Quarantine.strike("self-restore:" + internalName);
        return pinned;
    }

    /**
     * 2026-11-27（热修三）：修复改走 JVMTI {@code RedefineClasses}。
     *
     * <p>死锁现场（thread dump 实证）：</p>
     * <pre>
     * Render thread      : defineClass1 → AV MasterTransformer.transform → NativeAgentBridge.nativeAddTrackedClass（持类加载锁）
     * SelfRepair thread  : InstrumentationImpl.retransformClasses0   ← 我们
     * AV TailGuard thread: retransformModified → nativeAddTrackedClass  ← 被我们的 retransform 触发
     * </pre>
     *
     * <p>我们的每一次 {@code retransformClasses} 都会被 AV 的 TailGuard 记成"外部重定义"，
     * 它立刻 burst 再进 native tracker；和 render 线程的类定义撞在一起就 ABBA 死锁。</p>
     *
     * <p>JVMTI {@code RedefineClasses} <b>不跑 transformer</b>、也不计入
     * {@code getExternalRetransformCount()}，所以它能还原我们的类而不触发 AV 的 burst。
     * 不可用时才退回 retransform。</p>
     */
    public interface NativeRedefiner {
        int redefine(String dottedName, byte[] bytes);
    }

    private static volatile NativeRedefiner nativeRedefiner;

    public static void bindNative(NativeRedefiner r) {
        nativeRedefiner = r;
    }

    /** 修复线程：每 200ms 处理一个被标脏的类（一次一个，避免批量抢锁）。 */
    public static void repairTick(Instrumentation inst) {
        if (!enabled || inst == null || DIRTY.isEmpty() || !GuardRuntime.selfPinArmed()) {
            return;
        }
        String name;
        try {
            java.util.Iterator<String> it = DIRTY.iterator();
            if (!it.hasNext()) {
                return;
            }
            name = it.next();
        } catch (Throwable t) {
            return;
        }
        Class<?> type = loadedClass(inst, name);
        if (type == null) {
            DIRTY.remove(name);
            return;
        }

        // 1) 首选：JVMTI redefine（不触发任何 transformer / TailGuard）
        byte[] pinned = PINNED.get(name);
        NativeRedefiner redefiner = nativeRedefiner;
        if (redefiner != null && pinned != null) {
            try {
                int rc = redefiner.redefine(name.replace('/', '.'), pinned);
                if (rc == 0) {
                    DIRTY.remove(name);
                    RESTORED.incrementAndGet();
                    GuardRuntime.logNow("[SanctuaryAgent] SELF-RESTORED(native) " + name
                            + " pinned=" + pinned.length + "B/" + HASHES.get(name));
                    return;
                }
                GuardRuntime.log("[SanctuaryAgent] SELF-REPAIR-NATIVE-FAILED " + name + " rc=" + rc);
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] SELF-REPAIR-NATIVE-ERROR " + name + ": " + t);
            }
        }

        // 2) 兜底：Java retransform（会触发 AV TailGuard，只在 native 不可用时用）
        try {
            if (!inst.isModifiableClass(type)) {
                DIRTY.remove(name);
                return;
            }
            REPAIRING.set(Boolean.TRUE);
            // C1（2026-12-01）：表门现在会拦"非 trusted 的守卫类 retransform"，
            // 包括我们自己这条修复路径。这里必须进 trust 作用域，否则自愈会被静默拒绝
            // （restored 永远不涨，dirty 永远清不掉）。
            GuardRuntime.trustEnter();
            try {
                inst.retransformClasses(type);
            } finally {
                GuardRuntime.trustExit();
                REPAIRING.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            DIRTY.remove(name);
            GuardRuntime.log("[SanctuaryAgent] SELF-REPAIR-FAILED " + name + ": " + t);
        }
    }

    private static void pin(String internalName, byte[] bytes) {
        byte[] copy = bytes.clone();
        PINNED.put(internalName, copy);
        HASHES.put(internalName, hash(copy));
    }

    /**
     * 每 30 秒一轮：抢链头 + 对关键类做一次 retransform。
     *
     * <p>retransform 会让 JVM 把<b>当前</b>字节送进我们的 transformer；如果这些字节被别人改过，
     * {@link #intercept} 就会把它们换回钉住的版本。所以这个动作本身就是"体检 + 自愈"。</p>
     */
    public static void tick(Instrumentation inst) {
        if (!enabled || inst == null) {
            return;
        }
        // C5：先巡检两张表（不依赖 selfPinArmed：表门被换回是任何时候都可能发生的）。
        try {
            NativeLoader.patrolTables();
        } catch (Throwable ignored) {
        }
        if (!GuardRuntime.selfPinArmed()) {
            return;
        }
        CHECKS.incrementAndGet();
        try {
            TransformerPriority.pinToHead();
        } catch (Throwable ignored) {
        }
        // 2026-11-27（热修三）：不再周期性 retransform 探针类。
        // 每次 retransform 都会被 AV 的 TailGuard 记成"外部重定义"并触发 burst，
        // 叠在类定义上就是死锁。检测改由 transform() 里的 SELF-DIRTY 完成
        // （任何一次类定义/重定义都会经过我们），修复走 repairTick 的 JVMTI redefine。
        long now = System.currentTimeMillis();
        long last = LAST_REPORT.get();
        if (now - last > 60_000L && LAST_REPORT.compareAndSet(last, now)) {
            GuardRuntime.log(statusLine());
            publishStatus();
        }
    }

    private static Class<?> loadedClass(Instrumentation inst, String internalName) {
        String dotted = internalName.replace('/', '.');
        for (Class<?> type : inst.getAllLoadedClasses()) {
            if (dotted.equals(type.getName())) {
                return type;
            }
        }
        return null;
    }

    public static String statusLine() {
        return "[SanctuaryAgent] selfpin=" + (enabled ? "on" : "off")
                + " pinned=" + PINNED.size()
                + " dirty=" + DIRTY.size()
                + " checks=" + CHECKS.get()
                + " rewrites=" + REWRITES.get()
                + " restored=" + RESTORED.get()
                + " samples=" + sampleHashes();
    }

    /** 把状态推进 bootstrap 层的 GuardRuntime，让 /ga guard diag 能读到（mod 看不到 agent jar）。 */
    public static void publishStatus() {
        try {
            GuardRuntime.setSelfGuardStatus(statusLine());
        } catch (Throwable ignored) {
        }
    }

    private static String sampleHashes() {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, String> entry : HASHES.entrySet()) {
            if (n++ > 0) {
                sb.append(',');
            }
            String name = entry.getKey();
            int slash = name.lastIndexOf('/');
            sb.append(slash >= 0 ? name.substring(slash + 1) : name).append('=').append(entry.getValue());
            if (n >= 4) {
                break;
            }
        }
        return n == 0 ? "-" : sb.toString();
    }

    public static Set<String> pinnedNames() {
        return PINNED.keySet();
    }

    public static long restored() {
        return RESTORED.get();
    }

    /** SHA-256 前 16 位十六进制；只用于日志比对，不作为安全凭证。 */
    static String hash(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(bytes);
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(Character.forDigit((out[i] >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(out[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "????????????????";
        }
    }
}
