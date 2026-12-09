package sanctuary.agent;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Properties;

/**
 * Bootstrap-safe policy runtime for the Sanctuary agent.
 *
 * <p>Deliberately free of Minecraft imports: the agent is loaded before modlauncher and cannot
 * resolve game classes at transform time. Everything about a target is discovered reflectively.</p>
 */
public final class GuardRuntime {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static boolean protectOwned = true;
    private static boolean globalBan = false;
    private static boolean verbose = true;
    private static PrintWriter out;
    private static long denied;

    private static PrintWriter logOut;

    /** 版本号：用来确认打补丁的类链接到的到底是不是这一份 GuardRuntime。 */
    private static final int VERSION = 2;

    /**
     * 2026-11-27：自保恢复的"武装开关"。
     *
     * <p>实测：AV 在启动阶段会调 {@code HiddenClassDefeater.retrofitLoadedClasses}
     * 对所有已加载类做 retransform；如果我们在那一刻把钉住的字节还回去，
     * 它的 native retrofit 会一直重试 —— render 线程卡在
     * {@code NativeAgentBridge.nativeRetransformClasses} 里 100% CPU 出不来。</p>
     *
     * <p>所以：加载期只登记（pin），不还原；等 mod 侧 ServerStarted 调
     * {@link #armSelfPin()} 之后才开始还原。</p>
     */
    private static volatile boolean selfPinArmed;

    public static void armSelfPin() {
        if (!selfPinArmed) {
            selfPinArmed = true;
            logNow("[SanctuaryAgent] SELF-PIN ARMED");
        }
    }

    public static boolean selfPinArmed() {
        return selfPinArmed;
    }

    /**
     * 2026-11-27：给 mod 侧 diag 用。
     *
     * <p>原来 mod 用 {@code Class.forName("sanctuary.agent.Quarantine")} 读状态，
     * 而 Quarantine 在 bootstrap 层 —— 两边可能拿到不同的类/不同的静态表（实测 diag 的
     * tagged=0 与日志里的 QUARANTINE 矛盾）。统一从 GuardRuntime 转发，保证同一份。</p>
     */
    public static String quarantineStatus() {
        try {
            return Quarantine.statusLine();
        } catch (Throwable t) {
            return "[SanctuaryAgent] quarantine=error " + t;
        }
    }

    /**
     * 2026-11-27：mod 的类加载器。
     *
     * <p>agent 线程的 context classloader 是系统类加载器，看不到 mod 的
     * {@code NativeProbe} —— 这就是 {@code SELF-REPAIR-NATIVE-FAILED rc=-1} 的原因
     * （反射 Class.forName 失败，native redefine 从未执行）。</p>
     */
    private static volatile ClassLoader modLoader;

    public static void setModLoader(ClassLoader loader) {
        if (loader != null) {
            modLoader = loader;
        }
    }

    public static ClassLoader modLoader() {
        return modLoader;
    }

    static {
        System.out.println("[SanctuaryAgent] GuardRuntime v" + VERSION + " initialized");
    }

    private GuardRuntime() {
    }

    /** Agent-side console + file logging. The game's latest.log does not capture System.out. */
    public static void log(String message) {
        System.out.println(message);
        if (logOut != null) {
            logOut.println(message);
            flushIfDue();
            // 2026-12-01：诊断类关键行立即落盘。21:19 卡死时日志停在缓冲里，
            // 结果最需要证据的那一局什么都没留下。
            if (isCriticalLine(message)) {
                try {
                    logOut.flush();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isCriticalLine(String message) {
        return message.contains("DATAITEM")
                || message.contains("STUB-")
                || message.contains("bootstrap stub")
                || message.contains("TABLE-TAMPERED")
                || message.contains("VAULT-")
                || message.contains("GATE")
                || message.contains("DENIED")
                || message.contains("SELF-")
                || message.contains("QUARANTINE");
    }

    /**
     * 缓冲日志必须定期刷盘（2026-11-26 第二次修正）。
     *
     * <p>上一次为了性能把 autoflush 关掉、加了 64 KB 缓冲；结果守护线程很少写日志时，
     * 文件可以十几分钟不更新——排查时看起来像"agent 没启动"。这里按行数刷：</p>
     * <ul>
     *   <li>每 32 行刷一次（正常量级下每秒至多一次 IO）；</li>
     *   <li>关键行（{@code SELF-} / {@code QUARANTINE} / {@code DENIED}）立即刷，
     *       这些是排查自保是否生效的唯一证据。</li>
     * </ul>
     */
    private static void flushIfDue() {
        try {
            if (++logLines % 32 == 0) {
                logOut.flush();
            }
        } catch (Throwable ignored) {
        }
    }

    private static int logLines;

    /** 关键事件立刻落盘。 */
    public static void logNow(String message) {
        System.out.println(message);
        if (logOut != null) {
            try {
                logOut.println(message);
                logOut.flush();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 只在 verbose 时输出（2026-11-26）。
     *
     * <p>逐类的 {@code patched ...} 一行一条，十万个类就是十万次 {@code System.out.println}
     * 加十万次刷盘——JEI 注册配方时会加载大量类，那条路径上直接把加载拖成四分钟。
     * 这类诊断信息默认关掉，需要排查时用 {@code -Dverbose=true} 打开。</p>
     */
    public static void logVerbose(String message) {
        if (!verbose) {
            return;
        }
        System.out.println(message);
        if (logOut != null) {
            logOut.println(message);
        }
    }

    public static void init(Properties props) {
        protectOwned = !"false".equalsIgnoreCase(props.getProperty("protect_owned_golems", "true"));
        globalBan = "true".equalsIgnoreCase(props.getProperty("global_ban", "false"));
        // 2026-11-26: 默认关闭 verbose。逐类的 "patched ..." 日志在 JEI 注册配方那种批量加载场景下
        // 会产生十万行 + 十万次刷盘，直接把加载拖成四分钟。排查时用 -Dverbose=true 打开。
        verbose = "true".equalsIgnoreCase(props.getProperty("verbose", "false"));
        String agentLog = props.getProperty("agent_log", "sanctuary-agent.log");
        try {
            // 2026-11-26: 加缓冲。原来 autoflush=true 每条都刷盘，十万条日志全是同步 IO。
            logOut = new PrintWriter(new java.io.BufferedWriter(
                    new FileWriter(Paths.get(agentLog).toAbsolutePath().toFile(), true), 65536), false);
        } catch (IOException e) {
            System.out.println("[SanctuaryAgent] cannot open agent log: " + e);
        }
        String log = props.getProperty("violations", "sanctuary-violations.jsonl");
        try {
            Path p = Paths.get(log).toAbsolutePath();
            if (p.getParent() != null && !Files.exists(p.getParent())) {
                Files.createDirectories(p.getParent());
            }
            out = new PrintWriter(new FileWriter(p.toFile(), true), true);
            System.out.println("[SanctuaryAgent] violations -> " + p);
        } catch (IOException e) {
            System.out.println("[SanctuaryAgent] cannot open violation log: " + e);
        }
        log("[SanctuaryAgent] policy protectOwned=" + protectOwned
                + " globalBan=" + globalBan);
    }

    /**
     * Called at the head of every patched method.
     *
     * @param target the entity (or arbitrary object) the method is about; may be null
     * @param site   "Class.method" for the violation record
     * @return true when the call must be aborted with a default return value
     */
    public static boolean block(Object target, String site) {
        try {
            if (globalBan) {
                deny(target, site + " (global)");
                return true;
            }
            if (!protectOwned || target == null) {
                return false;
            }
            // 2026-11-12：生产环境里 getOwnerUUID 的反射可能失败（SRG/Forge 名差异），
            // 导致 isOwnedGolem 返回 false、Rule 入口全放行。PROTECTED/EXEMPT 是按 UUID
            // 字段判的，不受方法名影响，作为第二判据。
            if (!isOwnedGolem(target) && !isExempt(target)) {
                return false;
            }
            deny(target, site);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void deny(Object target, String site) {
        denied++;
        String uuid = String.valueOf(invoke(target, "getUUID"));
        String name = String.valueOf(invoke(target, "getName"));
        String owner = String.valueOf(invoke(target, "getOwnerUUID"));
        if (verbose) {
            log("[SanctuaryAgent] DENIED " + site
                    + " target=" + name + " uuid=" + uuid + " owner=" + owner);
        }
        if (out != null) {
            out.println("{\"time\":\"" + LocalDateTime.now().format(TS) + "\""
                    + ",\"site\":\"" + escape(site) + "\""
                    + ",\"target\":\"" + escape(name) + "\""
                    + ",\"uuid\":\"" + uuid + "\""
                    + ",\"owner\":\"" + owner + "\""
                    + ",\"targetClass\":\"" + target.getClass().getName() + "\""
                    + ",\"denied\":" + denied + "}");
        }
        // 把拒绝事件交回 mod 层：它负责给相关玩家那张命名纸。
        try {
            Class<?> bridge = Class.forName("a_silly_cat.golems_arsenal.guard.sanctuary.AgentBridge",
                    true, target.getClass().getClassLoader());
            bridge.getMethod("onDenied", Object.class, String.class).invoke(null, target, site);
        } catch (Throwable ignored) {
        }
    }

    private static Object invoke(Object target, String method) {
        try {
            Method m = target.getClass().getMethod(method);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Walk the hierarchy looking for the Modular Golems package, then require an owner. */
    private static boolean isOwnedGolem(Object target) {
        Class<?> c = target.getClass();
        boolean golem = false;
        for (int i = 0; i < 16 && c != null; i++, c = c.getSuperclass()) {
            if (c.getName().startsWith("dev.xkmc.modulargolems.")) {
                golem = true;
                break;
            }
        }
        if (!golem) {
            return false;
        }
        Object owner = invoke(target, "getOwnerUUID");
        if (owner == null) {
            owner = fieldOf(target, new String[]{"owner"});
        }
        return owner != null;
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static long deniedCount() {
        return denied;
    }

    /** 受保护实体的 UUID（由 mod 层通过 AgentBridge 推进来）。bootstrap 层只存 UUID，不碰游戏类。 */
    private static final java.util.Set<java.util.UUID> PROTECTED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void protect(java.util.UUID id) {
        if (id != null) {
            vaultPut(id);
            if (PROTECTED.add(id)) {
                log("[SanctuaryAgent] protecting uuid=" + id + " (total=" + PROTECTED.size() + ")");
            }
        }
    }

    public static void forget(java.util.UUID id) {
        if (id != null) {
            PROTECTED.remove(id);
            SEALED_HEALTH.remove(id);
            vaultForget(id);
        }
    }

    // ---- C4（2026-12-01）：native UUID 金库 ----
    //
    // 判据状态不能只放在 Java 集合里：对手一个 CallVoidMethod(Set#clear) 就能清空，
    // 而所有门都问"它受不受保护"。这里由 NativeLoader 注册一份 native 副本，
    // Java 集合降级为缓存；读的时候 native 有而 Java 没有 → 自愈并计数。
    public interface UuidVault {
        boolean has(java.util.UUID id);

        void put(java.util.UUID id);

        void forget(java.util.UUID id);

        int count();
    }

    private static volatile UuidVault UUID_VAULT;
    private static final java.util.concurrent.atomic.AtomicLong VAULT_RECOVERED =
            new java.util.concurrent.atomic.AtomicLong();

    public static void setUuidVault(UuidVault vault) {
        UUID_VAULT = vault;
    }

    private static boolean vaultHas(java.util.UUID id) {
        UuidVault vault = UUID_VAULT;
        if (vault == null || id == null) {
            return false;
        }
        try {
            return vault.has(id);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void vaultPut(java.util.UUID id) {
        UuidVault vault = UUID_VAULT;
        if (vault == null || id == null) {
            return;
        }
        try {
            vault.put(id);
        } catch (Throwable ignored) {
        }
    }

    private static void vaultForget(java.util.UUID id) {
        UuidVault vault = UUID_VAULT;
        if (vault == null || id == null) {
            return;
        }
        try {
            vault.forget(id);
        } catch (Throwable ignored) {
        }
    }

    /** 所有门统一走这里：Java 缓存 + native 金库（native 命中即自愈缓存）。 */
    private static boolean isProtectedId(java.util.UUID id) {
        if (id == null) {
            return false;
        }
        if (PROTECTED.contains(id)) {
            return true;
        }
        if (vaultHas(id)) {
            PROTECTED.add(id);
            long n = VAULT_RECOVERED.incrementAndGet();
            if (verbose && n <= 20) {
                log("[SanctuaryAgent] VAULT-RECOVERED uuid=" + id + " n=" + n);
            }
            return true;
        }
        return false;
    }

    public static String vaultStatusLine() {
        UuidVault vault = UUID_VAULT;
        int count;
        try {
            count = vault == null ? -1 : vault.count();
        } catch (Throwable t) {
            count = -2;
        }
        return "vault{uuids=" + count + " recovered=" + VAULT_RECOVERED.get() + "}";
    }

    /**
     * 2026-11-12：mod 层 {@code IdentityGuard} 把活体 UUID 换掉之后，agent 的
     * {@code PROTECTED} / {@code EXEMPT} 必须跟着换。否则 {@code isProtectedEntity}
     * 对新 UUID 恒 false，字段门和 {@code call*} 会突然放行——表现像"轮换后 agent 失效"。
     */
    public static void adoptIdentity(java.util.UUID old, java.util.UUID fresh) {
        if (old == null || fresh == null || old.equals(fresh)) {
            return;
        }
        PROTECTED.remove(old);
        vaultForget(old);
        // 即使旧 UUID 没在表里（例如 attach 前轮换），新 UUID 也必须进表：
        // 这个调用只由 mod 的 IdentityGuard 对受保护傀儡发起。
        PROTECTED.add(fresh);
        vaultPut(fresh);
        EXEMPT.remove(old);
        EXEMPT.add(fresh);
        // 旧名字进入假死名单：即使以后某个生成路径还带着旧 UUID，也不会被当成新实体。
        FAKE_DEAD.add(old);
        LAST_ROTATE.put(fresh, System.currentTimeMillis());
        log("[SanctuaryAgent] IDENTITY-BRIDGED " + old + " -> " + fresh
                + " protected=" + PROTECTED.size()
                + " exempt=" + EXEMPT.size()
                + " fakeDead=" + FAKE_DEAD.size());
    }

    // ------------------------------------------------------------------ JDK 反射门 (2026-11-28)
    //
    // AV 的删除链（Content/Item/EntityRemover）用两条反射路径，mixin 完全看不见：
    //   FindSetterMethod  : getDeclaredMethods 找 "health"/"sethealth"，setAccessible 后 Method.invoke
    //   SetAllBooleanField: getDeclaredFields + Field.setBoolean 改 removed/dead/isAddedToWorld
    // 所以在 java.lang.reflect.Method#invoke / Field#set* 入口直接拦：目标实体在 PROTECTED 里就抛。
    private static final ThreadLocal<Boolean> REFLECT_GUARD = ThreadLocal.withInitial(() -> false);
    private static final java.util.concurrent.atomic.AtomicLong REFLECT_DENIED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong FIELD_DENIED =
            new java.util.concurrent.atomic.AtomicLong();

    private static final java.util.Set<String> GUARD_FIELDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "f_146795_", "removalReason",
            "f_146801_", "isAddedToWorld",
            "f_20890_", "dead",
            "f_20919_", "deathTime",
            "f_19794_", "noPhysics",
            "f_19828_", "boundingBox",
            "f_146793_", "uuid"));

    public static long reflectDenied() {
        return REFLECT_DENIED.get();
    }

    public static long fieldDenied() {
        return FIELD_DENIED.get();
    }

    /** Method#invoke 入口：命中受保护实体 + 危险方法名 → 抛 {@link IllegalAccessException}。 */
    public static void reflectInvokeCheck(java.lang.reflect.Method method, Object target, Object[] args)
            throws java.lang.reflect.InvocationTargetException, IllegalAccessException {
        if (method == null || target == null) {
            return;
        }
        if (Boolean.TRUE.equals(REFLECT_GUARD.get())) {
            return;
        }
        String name = method.getName().toLowerCase(java.util.Locale.ROOT);
        boolean danger = name.contains("health") || name.contains("death") || name.contains("kill")
                || name.contains("remove") || name.contains("discard") || name.equals("die")
                || name.contains("setuuid") || name.contains("setpos");
        if (!danger) {
            return;
        }
        if (internalCaller()) {
            return;
        }
        REFLECT_GUARD.set(true);
        try {
            java.util.UUID id = uuidOfGate(target);
            if (id != null && isProtectedId(id)) {
                REFLECT_DENIED.incrementAndGet();
                log("[SanctuaryAgent] REFLECT-DENIED " + method.getDeclaringClass().getSimpleName()
                        + "#" + method.getName() + " uuid=" + id);
                throw new IllegalAccessException("[Sanctuary] reflective write blocked: " + method.getName());
            }
        } finally {
            REFLECT_GUARD.set(false);
        }
    }

    /** Field#set* 入口：命中受保护实体 + 守卫字段 → 抛 {@link IllegalAccessException}。 */
    public static void checkFieldWrite(java.lang.reflect.Field field, Object target)
            throws IllegalAccessException {
        if (field == null || target == null) {
            return;
        }
        if (Boolean.TRUE.equals(REFLECT_GUARD.get())) {
            return;
        }
        if (!GUARD_FIELDS.contains(field.getName())) {
            return;
        }
        // 2026-11-28：门不能拦自己。RemovalGuard.clearField / Anchor 也用反射写这些字段，
        // 拦掉会出现 "removed_reindexed 912 次但 removalReason 永远是 KILLED" 的死循环。
        if (internalCaller()) {
            return;
        }
        REFLECT_GUARD.set(true);
        try {
            java.util.UUID id = uuidOfGate(target);
            if (id != null && isProtectedId(id)) {
                FIELD_DENIED.incrementAndGet();
                log("[SanctuaryAgent] FIELD-DENIED " + field.getDeclaringClass().getSimpleName()
                        + "#" + field.getName() + " uuid=" + id);
                throw new IllegalAccessException("[Sanctuary] reflective field write blocked: " + field.getName());
            }
        } finally {
            REFLECT_GUARD.set(false);
        }
    }

    /** 调用方是不是我们自己的 mod（包名判断，不看类名白名单）。 */
    private static boolean internalCaller() {
        try {
            return java.lang.StackWalker.getInstance().walk(frames -> frames
                    .skip(2)
                    .limit(8)
                    .anyMatch(frame -> frame.getClassName().startsWith("a_silly_cat.golems_arsenal")));
        } catch (Throwable t) {
            return false;
        }
    }

    private static java.util.UUID uuidOfGate(Object target) {
        Class<?> type = target.getClass();
        // 正式环境里 Entity.getUUID 被重命名为 SRG m_20149_，先按两个名字试方法。
        for (String name : new String[]{"getUUID", "m_20149_"}) {
            try {
                Object value = type.getMethod(name).invoke(target);
                if (value instanceof java.util.UUID uuid) {
                    return uuid;
                }
            } catch (Throwable ignored) {
            }
        }
        // 方法都拿不到就直读字段（Field.get 不在门的范围内，不会递归）。
        for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
            for (String fieldName : new String[]{"uuid", "f_146793_"}) {
                try {
                    java.lang.reflect.Field field = k.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value instanceof java.util.UUID uuid) {
                        return uuid;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    public static java.util.Set<java.util.UUID> protectedIds() {        return PROTECTED;
    }

    // ------------------------------------------------------------------ 跨加载器入口
    //
    // 为什么需要它：agent 是外部 attach 进来的， SanctuaryAgent 只存在于系统类加载器；
    // mod 侧 Class.forName("sanctuary.agent.SanctuaryAgent") 会 ClassNotFoundException（实测）。
    // 但 GuardRuntime 在 bootstrap 层，所有加载器都看得见 —— 所以把"服务端起来了，可以开始
    // 周期重打了"这个信号挂在这里。

    private static volatile Runnable watchStarter;
    private static volatile boolean armPending;

    // ---- 数据驱动目标集（mod 启动时扫 jar 推过来） ----
    //
    // 不再靠类名前缀猜：mod 扫描 mods/*.jar 的每个 class，凡是引用
    // f_146795_ / f_135391_ / f_146801_ / setRemovalReason / removeServerLevelEntity
    // 这些原语的类，都作为 target 推进来。transform 判定只看这张表。

    private static final java.util.Set<String> TARGETS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile Runnable targetListener;

    public static void setTargetListener(Runnable listener) {
        targetListener = listener;
        if (listener != null && !TARGETS.isEmpty()) {
            try {
                listener.run();
            } catch (Throwable t) {
                log("[SanctuaryAgent] target listener failed: " + t);
            }
        }
    }

    /** @param dotted 点分类名（mod 侧扫 jar 得到的） */
    public static void addTargets(String[] dotted) {
        if (dotted == null) {
            return;
        }
        int added = 0;
        for (String name : dotted) {
            if (name != null && !name.isEmpty() && !isExcluded(name) && TARGETS.add(name.replace('.', '/'))) {
                added++;
            }
        }
        log("[SanctuaryAgent] data-driven targets added=" + added + " total=" + TARGETS.size());
        Runnable listener = targetListener;
        if (listener != null && added > 0) {
            try {
                listener.run();
            } catch (Throwable t) {
                log("[SanctuaryAgent] target listener failed: " + t);
            }
        }
    }

    // ---- 原生 hook 的回调（JNI 表桩 → 这里判） ----
    //
    // 返回 true = 允许写；false = 丢弃。DLL 侧的 SetObjectField/SetFloatField 会先问这里。
    private static long nativeBlocked;

    public static boolean nativeFieldWrite(Object target, String site) {
        try {
            if (target == null) {
                return true;
            }
            // C1（2026-12-01）：静态字段写。判据状态（PROTECTED/EXEMPT/SEALED_HEALTH）
            // 都是 static；JNI 的 SetStatic*Field 直接改它们，不经过任何方法门。
            // 只拦"我们自己包里的 static 字段"，其它类的静态写照常放行。
            if (target instanceof Class<?> type) {
                String name = type.getName();
                if (name.startsWith("a_silly_cat.golems_arsenal.")
                        || name.startsWith("sanctuary.agent.")) {
                    if (trusted()) {
                        return true;
                    }
                    nativeBlocked++;
                    if (verbose && nativeBlocked <= 40) {
                        log("[SanctuaryAgent] NATIVE-STATIC-DENIED " + site + " class=" + name);
                    }
                    return false;
                }
                return true;
            }
            if (trusted() || !isExempt(target)) {
                return true;
            }
            nativeBlocked++;
            if (verbose && nativeBlocked <= 40) {
                log("[SanctuaryAgent] NATIVE-DENIED " + site + " uuid=" + invoke(target, "getUUID"));
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static long nativeBlocked() {
        return nativeBlocked;
    }

    // ---- 原版关卡门（agent 直接改原版类，不依赖 mixin） ----

    private static long deniedData;
    private static long gateCalls;

    public static long gateCalls() {
        return gateCalls;
    }

    private static long deniedRemoval;

    /** SynchedEntityData#set 的入口门：受保护实体的任何数据写都拒。 */
    public static boolean guardDataItem(Object data, Object accessor, Object value, String site) {
        
        if (PROTECTED.isEmpty()) { return true; }gateCalls++;
        try {
            Object entity = entityOfData(data);
            if (gateCalls <= 5) {
                log("[SanctuaryAgent] gate#" + gateCalls + " entity=" + entity
                        + " protected=" + PROTECTED.size() + " trusted=" + trusted());
            }
            if (entity == null) {
                return true;
            }
            if (trusted() || !isExempt(entity)) {
                return true;
            }
            deniedData++;
            if (verbose && deniedData <= 40) {
                log("[SanctuaryAgent] DATA-DENIED " + site + " uuid=" + invoke(entity, "getUUID"));
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    /** Entity#setRemoved / #remove 的入口门。 */
    public static boolean blockRemoval(Object entity, String site) {
        try {
            if (entity == null || trusted() || !isExempt(entity)) {
                return false;
            }
            deniedRemoval++;
            if (verbose && deniedRemoval <= 40) {
                log("[SanctuaryAgent] REMOVE-DENIED " + site + " uuid=" + invoke(entity, "getUUID"));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static long deniedData() { return deniedData; }
    /** ClassInstanceMultiMap.remove(entity)：受保护实体从索引里摘除 → 假装成功。 */
    public static boolean blockIndexRemoval(Object entity, String site) {
        try {
            if (entity == null || trusted() || !isExempt(entity)) {
                return false;
            }
            deniedRemoval++;
            if (verbose && deniedRemoval <= 40) {
                log("[SanctuaryAgent] INDEX-DENIED " + site + " uuid=" + invoke(entity, "getUUID"));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** actuallyHurt / hurt 的直接伤害门：豁免实体上的致命/荒谬伤害直接丢弃。 */
    public static boolean blockHurt(Object entity, float amount, String site) {
        try {
            if (entity == null || trusted() || !isExempt(entity)) {
                return false;
            }
            if (amount < 1000.0F) {
                return false;   // 普通伤害放行；只挡"处决级"数值
            }
            deniedRemoval++;
            if (verbose && deniedRemoval <= 40) {
                log("[SanctuaryAgent] HURT-DENIED " + site + " amount=" + amount
                        + " uuid=" + invoke(entity, "getUUID"));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static long deniedRemoval() { return deniedRemoval; }

    private static final java.util.Map<Class<?>, java.lang.reflect.Field> ENTITY_OF_DATA =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Object entityOfData(Object data) {
        if (data == null) {
            return null;
        }
        java.lang.reflect.Field f = ENTITY_OF_DATA.computeIfAbsent(data.getClass(), c -> {
            for (String name : new String[]{"f_135344_", "entity"}) {
                try {
                    java.lang.reflect.Field fld = c.getDeclaredField(name);
                    fld.setAccessible(true);
                    return fld;
                } catch (Throwable ignored) {
                }
            }
            return null;
        });
        if (f == null) {
            return null;
        }
        try {
            return f.get(data);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自家 / 原版 / 框架永远不是目标。 */
    public static boolean isExcludedDotted(String dotted) {
        return isExcluded(dotted);
    }

    private static boolean isExcluded(String dotted) {
        return dotted.startsWith("a_silly_cat.") || dotted.startsWith("sanctuary.")
                || dotted.startsWith("net.minecraft.") || dotted.startsWith("net.minecraftforge.")
                || dotted.startsWith("com.mojang.") || dotted.startsWith("java.")
                || dotted.startsWith("javax.") || dotted.startsWith("jdk.") || dotted.startsWith("sun.")
                || dotted.startsWith("com.sun.") || dotted.startsWith("org.spongepowered.")
                || dotted.startsWith("org.objectweb.asm.") || dotted.startsWith("dev.xkmc.modulargolems.");
    }

    /**
     * 2026-11-26 自保：这些类持有的是<b>我们的判定状态</b>（受保护 UUID、密封血量、门开关）。
     *
     * <p>只认自己的包前缀，不认任何对手 —— 判据是"这是不是防御自己的状态"，
     * 而不是"谁在写"。所以换一个 mod 来写、换一种反射写法来写，处理完全一样。</p>
     *
     * <p>为什么必须单独判：{@code denyReflect} 原来的第一句是
     * {@code target == null → 放行}，而<b>静态字段的 target 恰好就是 null</b>，
     * 于是"反射把 PROTECTED 换成空表"这条最短路径一直是开着的。</p>
     */
    private static boolean isOwnState(Class<?> type) {
        if (type == null) {
            return false;
        }
        String name = type.getName();
        return name.startsWith("sanctuary.")
                || name.startsWith("a_silly_cat.golems_arsenal.guard.");
    }

    // ---- 身份轮换（"假死"装甲） ----
    //
    // 对方的死亡名单/墓碑（ClientPurge）、knownUuids、entityMap 全按 UUID 记。
    // 实体被拦下的那一刻，把它的 UUID 换掉：名单里留下的旧 UUID 指向一个不存在的实体，
    // 傀儡以新身份继续存在 —— 不需要复制 NBT、不需要重建实体。

    private static final java.util.Set<java.util.UUID> FAKE_DEAD =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Map<java.util.UUID, Long> LAST_ROTATE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 实体从 NBT 生成时的洗身份：如果 NBT 里的 UUID 在"假死名单"里，换成新的。
     *
     * <p>这就是"玩家手里的傀儡放出来还是原来那只、但不再被秒清"的实现点：
     * 物品里存的是旧 UUID（对方名单里正好有），生成前洗掉即可。</p>
     */
    public static void scrubSpawnTag(Object tag) {
        try {
            if (tag == null || FAKE_DEAD.isEmpty()) {
                return;
            }
            Object old = callWith(tag, new String[]{"m_25975_", "getUUID"}, new Class<?>[]{String.class}, new Object[]{"UUID"});
            if (!(old instanceof java.util.UUID uuid) || !FAKE_DEAD.contains(uuid)) {
                return;
            }
            java.util.UUID fresh = java.util.UUID.randomUUID();
            callWith(tag, new String[]{"m_128362_", "putUUID"},
                    new Class<?>[]{String.class, java.util.UUID.class}, new Object[]{"UUID", fresh});
            FAKE_DEAD.add(fresh);
            log("[SanctuaryAgent] SPAWN-UUID-WASHED " + uuid + " -> " + fresh);
        } catch (Throwable ignored) {
        }
    }

    private static Object callWith(Object target, String[] names, Class<?>[] types, Object[] args) {
        Object m = methodAny(target.getClass(), names, types);
        if (m instanceof java.lang.reflect.Method mm) {
            try {
                return mm.invoke(target, args);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---- 统一豁免（所有门的唯一判据来源） ----
    //
    // 受保护名单 + 手动豁免 + 未来的标签/会话令牌，全部从这里进。
    // 门只问一句 isExempt(entity)，不各自判断 —— 避免"有的门认、有的门不认"。

    private static final java.util.Set<java.util.UUID> EXEMPT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void setExempt(java.util.UUID uuid, boolean exempt) {
        if (uuid == null) {
            return;
        }
        if (exempt) {
            EXEMPT.add(uuid);
        } else {
            EXEMPT.remove(uuid);
        }
    }

    public static java.util.Set<java.util.UUID> exemptIds() {
        return EXEMPT;
    }

    public static int exemptCount() {
        return EXEMPT.size();
    }

    /** 所有门共用的唯一判据。 */
    public static boolean isExempt(Object entity) {
        if (entity == null) {
            return false;
        }
        try {
            if (isProtectedEntity(entity)) {
                return true;
            }
            Object id = invoke(entity, "getUUID");
            return id instanceof java.util.UUID uuid && EXEMPT.contains(uuid);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isFakeDead(java.util.UUID uuid) {
        return uuid != null && FAKE_DEAD.contains(uuid);
    }

    public static int fakeDeadCount() {
        return FAKE_DEAD.size();
    }

    /** 把一个实体的身份换掉；返回 true 表示已轮换。 */
    public static boolean rotateIdentity(Object entity) {
        try {
            Object idObj = call(entity, new String[]{"m_20148_", "getUUID"});
            if (!(idObj instanceof java.util.UUID old)) {
                return false;
            }
            long now = System.currentTimeMillis();
            Long last = LAST_ROTATE.get(old);
            if (last != null && now - last < 5000L) {
                return false;
            }
            java.util.UUID fresh = java.util.UUID.randomUUID();
            if (!applyUuid(entity, fresh)) {
                return false;
            }
            FAKE_DEAD.add(old);
            LAST_ROTATE.put(fresh, now);
            updateKnownUuids(entity, old, fresh);
            log("[SanctuaryAgent] IDENTITY-ROTATED " + old + " -> " + fresh
                    + " fakeDead=" + FAKE_DEAD.size());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean applyUuid(Object entity, java.util.UUID fresh) {
        Object setter = methodAny(entity.getClass(), new String[]{"m_20084_", "setUUID"},
                java.util.UUID.class);
        if (setter instanceof java.lang.reflect.Method m) {
            try {
                m.invoke(entity, fresh);
                return true;
            } catch (Throwable ignored) {
            }
        }
        for (String field : new String[]{"f_19820_", "uuid"}) {
            try {
                java.lang.reflect.Field f = entity.getClass().getSuperclass() != null
                        ? findField(entity.getClass(), field) : null;
                if (f != null) {
                    f.set(entity, fresh);
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static java.lang.reflect.Field findField(Class<?> start, String name) {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 让关卡侧的 knownUuids 跟着换，避免下次保存时又用旧 UUID。 */
    private static void updateKnownUuids(Object entity, java.util.UUID old, java.util.UUID fresh) {
        try {
            Object level = call(entity, new String[]{"m_9236_", "level"});
            if (level == null) {
                return;
            }
            Object manager = fieldOf(level, new String[]{"f_143244_", "entityManager"});
            if (manager == null) {
                return;
            }
            Object known = fieldOf(manager, new String[]{"f_157491_", "knownUuids"});
            if (known instanceof java.util.Set<?> set) {
                @SuppressWarnings("unchecked")
                java.util.Set<Object> raw = (java.util.Set<Object>) set;
                raw.remove(old);
                raw.add(fresh);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object fieldOf(Object target, String[] names) {
        for (String name : names) {
            java.lang.reflect.Field f = findField(target.getClass(), name);
            if (f != null) {
                try {
                    return f.get(target);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object call(Object target, String[] names) {
        if (target == null) {
            return null;
        }
        for (String name : names) {
            try {
                Object found = methodAny(target.getClass(), new String[]{name});
                if (found instanceof java.lang.reflect.Method mm) {
                    return mm.invoke(target);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object methodAny(Class<?> start, String[] names, Class<?>... types) {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            for (String name : names) {
                try {
                    java.lang.reflect.Method m = c.getDeclaredMethod(name, types);
                    m.setAccessible(true);
                    return m;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    // ---- 全 JVM 唯一的一次性开关（bootstrap 层，多次 attach 也只有一个实例） ----
    private static volatile boolean startedOnce;

    public static synchronized boolean beginStart() {
        if (startedOnce) {
            return false;
        }
        startedOnce = true;
        return true;
    }

    public static boolean isTarget(String internalName) {
        return internalName != null && TARGETS.contains(internalName);
    }

    public static int targetCount() {
        return TARGETS.size();
    }

    public static void setWatchStarter(Runnable starter) {
        watchStarter = starter;
        // agent 的 attach 可能晚于 ServerStartedEvent：那次 request 先记下来，这里补发。
        if (armPending && starter != null) {
            armPending = false;
            try {
                starter.run();
            } catch (Throwable t) {
                log("[SanctuaryAgent] deferred armWatch failed: " + t);
            }
        }
    }

    /** mod 侧在 ServerStartedEvent 调用。 */
    public static void requestArmWatch() {
        Runnable starter = watchStarter;
        if (starter == null) {
            armPending = true;
            log("[SanctuaryAgent] armWatch requested before attach; will fire on registration");
            return;
        }
        try {
            starter.run();
        } catch (Throwable t) {
            log("[SanctuaryAgent] requestArmWatch failed: " + t);
        }
    }

    // ------------------------------------------------------------------ 字段写门（引擎层）
    //
    // SanctuaryTransformer 把目标字段的 PUTFIELD 换成这些静态调用：
    //   [obj, value] → LDC site → INVOKESTATIC putX(Object, T, String)V
    // LDC 只压一个常量、静态调用消费三个槽，栈是"中立"的，不需要 DUP 技巧。
    // 允许时用反射把值写回去；受保护实体直接丢弃。

    private static final java.util.Map<String, java.lang.reflect.Field> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static long fieldDenied;
    private static boolean blockForeignDataItem = true;

    /**
     * 直写门的开关（2026-12-01）：{@code -Dsanctuary.dataitem=false}。
     *
     * <p>门本身按"实例身份"作用域：只有 mod 侧登记过的（受保护傀儡的血格）才会被拒，
     * 其它实体/其它 mod 的 DataItem 写入路径与未装 agent 完全一致。</p>
     */
    private static final boolean DATAITEM_GATE =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.dataitem", "true"));

    public static long fieldDeniedCount() {
        return fieldDenied;
    }

    public static void putObject(Object target, Object value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).set(target, value);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    public static void putInt(Object target, int value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).setInt(target, value);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    public static void putBoolean(Object target, int value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).setBoolean(target, value != 0);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    public static void putLong(Object target, long value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).setLong(target, value);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    public static void putFloat(Object target, float value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).setFloat(target, value);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    public static void putDouble(Object target, double value, String site) {
        probe(site);
        if (denyField(target, site)) {
            return;
        }
        try {
            field(site, target.getClass()).setDouble(target, value);
        } catch (Throwable t) {
            fail(site, t);
        }
    }

    /**
     * 统一入口门：按<b>调用方身份</b>判，不按类名清单。
     *
     * <p>调用方是 transformer 在改调用点时静态写进去的常量（不跑 StackWalker，零成本）。
     * 策略：</p>
     * <ul>
     *   <li>目标不是受保护实体 → 放行；</li>
     *   <li>调用方在白名单（原版 / Forge / 宿主 / 我们自己）→ 放行；</li>
     *   <li>其余 → 拒绝并打 {@code CALLER} 记录（谁在调什么、目标是谁）。</li>
     * </ul>
     */
    private static boolean allowCall(Object target, String caller, String callerMethod, String site) {
        if (target == null) {
            return true;
        }
        if (!isProtectedEntity(target)) {
            return true;
        }
        if (trusted() || allowedCaller(caller)) {
            return true;
        }
        deniedCalls++;
        if (verbose && deniedCalls <= 40) {
            log("[SanctuaryAgent] CALLER-DENIED " + caller + "#" + callerMethod
                    + " -> " + site + " uuid=" + invoke(target, "getUUID"));
        }
        // 行为标签：这次越权是"谁"做的，就给那一帧打标签；下一次它连方法体都不会跑。
        Quarantine.strike("call:" + site);
        return false;
    }

    private static long deniedCalls;

    public static long deniedCalls() {
        return deniedCalls;
    }

    private static boolean allowedCaller(String caller) {
        if (caller == null) {
            return false;
        }
        for (String prefix : CALLER_WHITELIST) {
            if (caller.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static final String[] CALLER_WHITELIST = {
            "net/minecraft/", "net/minecraftforge/", "com/mojang/", "java/", "javax/",
            "sun/", "jdk/", "org/spongepowered/", "org/objectweb/asm/",
            "dev/xkmc/modulargolems/", "dev/xkmc/l2", "a_silly_cat/golems_arsenal/"
    };

    // ---- 敏感方法的替身（栈中立：只多压三个常量） ----

    public static void callSetHealth(Object target, float amount,
                                     String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeVoid(target, site, new Class<?>[]{float.class}, new Object[]{amount});
    }

    public static void callSetRemoved(Object target, Object reason,
                                      String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeVoid(target, site, new Class<?>[]{reasonClass(reason)}, new Object[]{reason});
    }

    public static void callRemove(Object target, Object reason,
                                  String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeVoid(target, site, new Class<?>[]{reasonClass(reason)}, new Object[]{reason});
    }

    /**
     * {@code Entity.discard()} 的调用点门（pigzilla 这类 MCreator boss 的主杀法）。
     *
     * <p>discard → {@code remove(DISCARDED)} → {@code setRemoved}，后两步都在原版类内部完成，
     * agent 的 mod 类调用点门只看得见最外层的 {@code discard()}。这里把它一起拦。</p>
     */
    public static void callDiscard(Object target, String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeNoArg(target, site, "m_146870_", "discard");
    }

    private static void invokeNoArg(Object target, String site, String srg, String mojmap) {
        for (String name : new String[]{srg, mojmap}) {
            try {
                java.lang.reflect.Method m = target.getClass().getMethod(name);
                m.setAccessible(true);
                m.invoke(target);
                return;
            } catch (Throwable ignored) {
            }
        }
        fail(site, new IllegalStateException("no " + srg + "/" + mojmap + " on " + target.getClass().getName()));
    }

    public static void callKill(Object target, String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeVoid(target, site, new Class<?>[0], new Object[0]);
    }

    public static void callDie(Object target, Object source,
                               String caller, String callerMethod, String site) {
        if (!allowCall(target, caller, callerMethod, site)) {
            return;
        }
        invokeVoid(target, site, new Class<?>[]{paramClass(source)}, new Object[]{source});
    }

    private static Class<?> reasonClass(Object reason) {
        return reason == null
                ? netMinecraftRemovalReason()
                : reason.getClass();
    }

    private static Class<?> paramClass(Object value) {
        return value == null ? Object.class : value.getClass();
    }

    private static Class<?> netMinecraftRemovalReason() {
        return Object.class;
    }

    private static void invokeVoid(Object target, String site, Class<?>[] types, Object[] args) {
        try {
            methodExact(target.getClass(), site, types).invoke(target, args);
        } catch (Throwable t) {
            if (verbose && deniedCalls <= 40) {
                log("[SanctuaryAgent] call forward failed " + site + ": " + t);
            }
        }
    }

    private static java.lang.reflect.Method methodExact(Class<?> start, String site, Class<?>[] types)
            throws NoSuchMethodException {
        String name = site.substring(site.lastIndexOf('.') + 1);
        String srg = SRG.get(name);
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(site);
    }

    /**
     * 一次字段写要不要丢。
     *
     * <p>{@code DataItem.f_135391_} 没有反向指针（拿不到它属于谁），所以走"外来一律拒"：
     * 白名单（原版 / 宿主 / 我们自己）根本不会被 transformer 改写，能走到这里的都是外来模组。
     * 其余字段（坐标 / removalReason / canUpdate / isAddedToWorld）按 UUID 判。</p>
     */
    /**
     * 探针：确认补丁代码到底有没有进来。
     *
     * <p>前面一次实测里 {@code patched ... fields=3} 出现了、{@code FIELD-DENIED} 却是 0 ——
     * 说明补丁要么没执行，要么执行时抛了被对方 {@code catch (Throwable)} 吞掉的
     * {@code NoSuchMethodError}。这条日志把两种情况分开。</p>
     */
    private static void probe(String site) {
        try {
            probeCount++;
            if (probeCount <= 40 || probeCount % 200 == 0) {
                log("[SanctuaryAgent] FIELD-CALL #" + probeCount + " " + site);
            }
        } catch (Throwable ignored) {
        }
    }

    private static long probeCount;

    /** 方法入口探针：每个 site 只打一次，确认"这个方法到底跑没跑"。 */
    private static final java.util.Set<String> TRACED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void trace(String site) {
        try {
            if (TRACED.add(site)) {
                log("[SanctuaryAgent] ENTER " + site);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean denyField(Object target, String site) {
        try {
            
            if (trusted()) { return false; }if (target == null) {
                return false;
            }
            if (site.endsWith(".f_135391_")) {
                // 2026-12-01：从"任何 DataItem 都不许写"收窄成"只拦登记过的血格"。
                // 登记由 mod 侧在受保护傀儡进世界时推进来（protectDataItem），
                // 别的实体/别的 mod 的 DataItem 永远不在集合里 → 行为与未装 agent 一致。
                if (!blockForeignDataItem || !DATAITEM_GATE) {
                    return false;
                }
                if (!isProtectedDataItem(target)) {
                    return false;
                }
                fieldDenied++;
                if (verbose && fieldDenied <= 80) {
                    log("[SanctuaryAgent] DATAITEM-DENIED " + site
                            + " class=" + target.getClass().getName());
                }
                return true;
            }
            if (!isProtected(target)) {
                return false;
            }
            fieldDenied++;
            if (verbose) {
                log("[SanctuaryAgent] FIELD-DENIED " + site + " uuid=" + invoke(target, "getUUID"));
            }
            Quarantine.strike("field:" + site);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 受保护判定。
     *
     * <p><b>2026-11-22 致命 bug</b>：这里原来是 {@code invoke(target, "getUUID")}，
     * 而运行时（SRG）方法名是 {@code m_20148_}，没有 {@code getUUID} → 反射抛
     * NoSuchMethodException → 恒返回 null → <b>所有字段门/Unsafe 门/call 门全部放行</b>。
     * 日志里 {@code HEALTH-WRITE-DENIED uuid=null}、{@code FIELD-DENIED 0} 就是这么来的。</p>
     *
     * <p>现在改成先读 UUID 字段（{@code f_19820_}），再退回方法调用（开发环境）。</p>
     */
    private static boolean isProtected(Object target) {
        if (target == null) {
            return false;
        }
        java.util.UUID uuid = uuidOf(target);
        if (uuid != null) {
            return isProtectedId(uuid);
        }
        Object id = invoke(target, "getUUID");
        if (id == null) {
            id = invoke(target, "m_20148_");
        }
        return id instanceof java.util.UUID u && isProtectedId(u);
    }

    private static java.lang.reflect.Field field(String site, Class<?> start) throws Exception {
        String key = site + "@" + start.getName();
        java.lang.reflect.Field cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        String name = site.substring(site.lastIndexOf('.') + 1);
        String srg = SRG.get(name);
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(site);
    }

    private static void fail(String site, Throwable t) {
        if (verbose) {
            log("[SanctuaryAgent] field write failed " + site + ": " + t);
        }
    }

    // ------------------------------------------------------------------ 读侧掩护（线程级）
    //
    // 由 SanctuaryTransformer 把敌对类里的
    //   getHealth()F / getMaxHealth()F          → GuardRuntime.readFloat(Object, String)F
    //   DataItem.f_135391_ 的 GETFIELD          → GuardRuntime.readObject(Object, String)Object
    // 换成这些静态调用。栈仍然是中立的（只多压一个 site 常量）。
    //
    // 判据是"线程级"的：只有进了 TRUST 作用域的线程拿得到真值，其余线程（原版、别的模组、
    // 攻击方在异步线程里的补刀）一律拿到掩护值。这也是"抓不到血量"的实现方式。

    public static final float DECOY = 1.0E9F;

    private static final java.lang.ThreadLocal<int[]> TRUST =
            java.lang.ThreadLocal.withInitial(() -> new int[1]);
    private static final java.util.Map<String, java.lang.reflect.Method> METHOD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static long hiddenReads;

    public static void trustEnter() {
        TRUST.get()[0]++;
    }

    public static void trustExit() {
        int[] depth = TRUST.get();
        if (depth[0] > 0) {
            depth[0]--;
        }
    }

    public static boolean trusted() {
        return TRUST.get()[0] > 0;
    }

    public static long hiddenReads() {
        return hiddenReads;
    }

    /** getHealth / getMaxHealth 的替身。 */
    public static float readFloat(Object target, String site) {
        if (target == null) {
            return 0.0F;
        }
        if (!trusted() && isProtectedEntity(target)) {
            hiddenReads++;
            if (verbose && hiddenReads <= 20) {
                log("[SanctuaryAgent] HIDDEN " + site + " uuid=" + invoke(target, "getUUID") + " -> " + DECOY);
            }
            return DECOY;
        }
        try {
            java.lang.reflect.Method m = method(site, target.getClass(), 0);
            Object value = m.invoke(target);
            return value instanceof Number n ? n.floatValue() : 0.0F;
        } catch (Throwable t) {
            return 0.0F;
        }
    }

    /**
     * {@code DataItem.f_135391_} 的 GETFIELD 替身。
     *
     * <p>DataItem 没有反向指针，拿不到它属于谁，所以对敌对类一律返回掩护值。</p>
     *
     * <p><b>这里必须是"永远不等于血量"的值</b>：AV 的 {@code entityDataModify} 判据是
     * {@code item.value == entity.getHealth()}，两边如果都返回同一个掩护值（比如都 1e9），
     * 相等反而成立，它就会照写不误。用 {@code Float.MIN_VALUE}：
     * 它仍是 Float（不会让对方的 {@code instanceof Float} 分支落空），但数值上不可能等于
     * {@link #DECOY} 或真实血量，所以那个 if 永远进不去。</p>
     */
    public static Object readObject(Object target, String site) {
        if (target == null) {
            return null;
        }
        if (!trusted()) {
            hiddenReads++;
            if (verbose && hiddenReads <= 20) {
                log("[SanctuaryAgent] HIDDEN " + site + " -> " + DATA_DECOY);
            }
            return DATA_DECOY;
        }
        try {
            java.lang.reflect.Method m = method(site, target.getClass(), 0);
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    /** DataItem 读掩护值：类型是 Float，但数值永远碰不上真实血量/血量掩护值。 */
    private static final Float DATA_DECOY = Float.MIN_VALUE;

    /** 简单名 → SRG 别名（运行时是 SRG，简单名找不到就等于永远判 false）。 */
    private static final java.util.Map<String, String> SRG = java.util.Map.of(
            "getUUID", "m_20148_",
            "isRemoved", "m_213877_",
            "getHealth", "m_21223_",
            "getMaxHealth", "m_21233_",
            "level", "m_9236_",
            "discard", "m_6074_",
            "isAlive", "m_6084_",
            "getRemovalReason", "m_214078_");

    private static boolean isProtectedEntity(Object target) {
        try {
            Object id = fieldOf(target, new String[]{"f_19820_", "uuid"});
            return id instanceof java.util.UUID uuid && isProtectedId(uuid);
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ generic terminal gates
    // No mod names here.  Deny only when the target/key is a protected entity (or an
    // index container that still holds one) and we are not in a rebuild scope.

    // ------------------------------------------------------------------ 读侧 UUID 掩码（2026-11-29）
    //
    // 目的：让"记录 UUID"这件事对其他 mod 失效 —— 击杀名单 / 墓碑 / 去重表 / 缓存，
    // 记下来的都是一个会话内稳定、但和解不上的诱饵。他们拿诱饵去 level.getEntity(uuid)
    // 或按 UUID 查表都查不到，后续补刀直接打空（"打不成"）。
    //
    // 边界（很重要）：
    //   * 只对**受保护傀儡**生效；玩家 / 其他生物一律返回真值（否则 l2lib 的 TARGET_MAP
    //     这类按 player UUID 建表的路径会被打坏）。
    //   * 宿主 jar 里的调用不掩码（收回 / 存档 / 升级数据需要真 UUID），由 transformer
    //     在改写调用点时按 code source 判断，不看包名。
    //   * 我们自己的类不经过改写；作用域内（trusted）读到真值。
    //   * 诱饵 = 真值 XOR 会话随机盐。XOR 可逆，所以将来若需要把诱饵换回真身，
    //     再 XOR 一次即可，不需要维护反查表。

    private static final java.security.SecureRandom UUID_RNG = new java.security.SecureRandom();
    private static final long UUID_SALT_HI = UUID_RNG.nextLong();
    private static final long UUID_SALT_LO = UUID_RNG.nextLong();
    private static final java.util.concurrent.atomic.AtomicLong UUID_MASKS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 会话内稳定的诱饵 UUID（同一个真值永远得到同一个诱饵）。 */
    private static java.util.UUID decoyUuid(java.util.UUID real) {
        return new java.util.UUID(real.getMostSignificantBits() ^ UUID_SALT_HI,
                real.getLeastSignificantBits() ^ UUID_SALT_LO);
    }

    /** 反向：诱饵 → 真值（XOR 对称，同一个函数）。 */
    public static java.util.UUID unmaskUuid(java.util.UUID masked) {
        return masked == null ? null : decoyUuid(masked);
    }

    public static long uuidMaskCount() {
        return UUID_MASKS.get();
    }

    /**
     * {@code Entity#getUUID()} 在 mod 调用点的替身。
     *
     * @param entity 接收者（可能为 null）
     * @param site   transformer 静态写入的 "类.方法" 常量，零成本
     */
    public static java.util.UUID readUuid(Object entity, String site) {
        try {
            Object raw = call(entity, new String[]{"m_20148_", "getUUID"});
            if (!(raw instanceof java.util.UUID real)) {
                return null;
            }
            // 只有受保护傀儡才需要掩码；其余实体（玩家等）保持真值。
            if (!isProtectedEntity(entity) && !isSealed(entity)) {
                return real;
            }
            if (trusted()) {
                return real;
            }
            UUID_MASKS.incrementAndGet();
            if (verbose && UUID_MASKS.get() <= 20) {
                log("[SanctuaryAgent] UUID-MASK site=" + site + " (decoy served)");
            }
            return decoyUuid(real);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- JVMTI gate (2026-11-30) ----
    // Called from the DLL's swapped jvmtiEnv entries. Only our own trusted scope (the
    // agent's own retransforms) is allowed; everything else gets JVMTI_ERROR_NOT_AVAILABLE.
    private static final java.util.concurrent.atomic.AtomicLong JVMTI_DENIED =
            new java.util.concurrent.atomic.AtomicLong();

    public static long jvmtiDenied() {
        return JVMTI_DENIED.get();
    }

    public static boolean nativeJvmtiAllowed(String op) {
        // 2026-12-01：表门现在真的会拒绝第三方 retransform（以前 g_vm 恒 NULL，根本没装）。
        // 为了能单独二分，给它一个"只放行、不卸载"的开关：
        //   -Dsanctuary.jvmtitable=false  → 表仍被替换，但一律放行（等价于旧行为）
        //   -Dsanctuary.jnitable=false    → 整个 DLL 不安装（连 JNI 字段门一起关）
        if ("false".equalsIgnoreCase(System.getProperty("sanctuary.jvmtitable", "true"))) {
            return true;
        }
        try {
            if (trusted()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        long n = JVMTI_DENIED.incrementAndGet();
        String site = jvmtiSite();
        JVMTI_SITES.merge(op + "@" + site, 1, Integer::sum);
        if (JVMTI_LOGGED.add(site) && JVMTI_LOGGED.size() <= 12) {
            log("[SanctuaryAgent] JVMTI-DENIED " + op + " from " + site + " n=" + n);
        }
        return false;
    }

    // ---- JVMTI 拒绝的调用方（2026-12-01：回答"是谁在被拒"） ----
    private static final java.util.Map<String, Integer> JVMTI_SITES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<String> JVMTI_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static String jvmtiSite() {
        try {
            return java.lang.StackWalker.getInstance().walk(frames -> frames
                    .filter(f -> !f.getClassName().startsWith("java.")
                            && !f.getClassName().startsWith("jdk.")
                            && !f.getClassName().startsWith("sun.")
                            && !f.getClassName().startsWith("sanctuary.agent.GuardRuntime"))
                    .findFirst()
                    .map(f -> f.getClassName() + "#" + f.getMethodName())
                    .orElse("?"));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 被拒的 op@调用方，按次数排序（diag 用）。 */
    public static String jvmtiSites() {
        if (JVMTI_SITES.isEmpty()) {
            return "none";
        }
        return JVMTI_SITES.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(4)
                .map(e -> e.getKey() + "x" + e.getValue())
                .reduce((a, b) -> a + " " + b)
                .orElse("none");
    }

    // ---- native 诊断快照（2026-12-01）----
    //
    // NativeLoader（在 agent jar 里，mod 的 classloader 看不到）把 DLL 自报的状态推进这里；
    // GuardRuntime 在 bootstrap 层，mod 侧 AgentBridge 用反射就能读到。
    // 这样 /ga guard diag 才可能显示 "native gate=… blocked=…"，而不是 n/a。
    private static volatile String NATIVE_DIAG = "native=off";

    /** NativeLoader 安装后注册：每次读 diag 都现场问一次 DLL，避免显示安装时的旧快照。 */
    private static volatile java.util.function.Supplier<String> NATIVE_DIAG_SUPPLIER;

    public static void setNativeDiag(String value) {
        if (value != null && !value.isEmpty()) {
            NATIVE_DIAG = value;
        }
    }

    public static void setNativeDiagSupplier(java.util.function.Supplier<String> supplier) {
        NATIVE_DIAG_SUPPLIER = supplier;
    }

    public static String nativeDiag() {
        java.util.function.Supplier<String> supplier = NATIVE_DIAG_SUPPLIER;
        if (supplier != null) {
            try {
                String fresh = supplier.get();
                if (fresh != null && !fresh.isEmpty()) {
                    NATIVE_DIAG = fresh;
                }
            } catch (Throwable ignored) {
            }
        }
        return NATIVE_DIAG;
    }

    /** C3：SelfGuard 的状态快照（mod 侧通过反射读）。 */
    private static volatile String SELF_GUARD_STATUS = "selfpin=?";

    public static void setSelfGuardStatus(String value) {
        if (value != null && !value.isEmpty()) {
            SELF_GUARD_STATUS = value;
        }
    }

    public static String selfGuardStatus() {
        return SELF_GUARD_STATUS;
    }
    public static void reflectSet(java.lang.reflect.Field field, Object target, Object value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.set(target, value);
        } catch (Throwable t) {
            fail("Field.set", t);
        }
    }

    public static void reflectSetBoolean(java.lang.reflect.Field field, Object target, boolean value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.setBoolean(target, value);
        } catch (Throwable t) {
            fail("Field.setBoolean", t);
        }
    }

    public static void reflectSetInt(java.lang.reflect.Field field, Object target, int value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.setInt(target, value);
        } catch (Throwable t) {
            fail("Field.setInt", t);
        }
    }

    public static void reflectSetFloat(java.lang.reflect.Field field, Object target, float value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.setFloat(target, value);
        } catch (Throwable t) {
            fail("Field.setFloat", t);
        }
    }

    public static void reflectSetDouble(java.lang.reflect.Field field, Object target, double value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.setDouble(target, value);
        } catch (Throwable t) {
            fail("Field.setDouble", t);
        }
    }

    public static void reflectSetLong(java.lang.reflect.Field field, Object target, long value) {
        if (denyReflect(field, target, value)) {
            return;
        }
        try {
            field.setLong(target, value);
        } catch (Throwable t) {
            fail("Field.setLong", t);
        }
    }

    // ------------------------------------------------------------------ unsafe / varhandle write gates
    // 2026-11-21: 直接改写字段/内存的入口。transformer 把这些调用点换成下面的静态方法；
    // 目标受保护时整次写被丢弃，而不是等 section/lookup 被写坏后再修。
    private static final java.util.Map<String, java.lang.reflect.Method> UNSAFE_METHODS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<String> UNSAFE_FAILED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static java.lang.reflect.Method unsafeMethod(Object unsafe, String name,
                                                          Class<?>... params) throws Exception {
        String key = unsafe.getClass().getName() + "#" + name + java.util.Arrays.toString(params);
        java.lang.reflect.Method cached = UNSAFE_METHODS.get(key);
        if (cached != null) {
            return cached;
        }
        java.lang.reflect.Method method = unsafe.getClass().getMethod(name, params);
        method.setAccessible(true);
        UNSAFE_METHODS.put(key, method);
        return method;
    }

    private static boolean denyUnsafe(Object target, String site) {
        if (target == null || trusted()) {
            return false;
        }
        try {
            if (isProtected(target) || isProtectedDataItem(target) || containsProtected(target)) {
                fieldDenied++;
                if (verbose && fieldDenied <= 80) {
                    log("[SanctuaryAgent] UNSAFE-DENIED " + site + " target="
                            + target.getClass().getName() + " uuid=" + invoke(target, "getUUID"));
                }
                Quarantine.strike("unsafe:" + site);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void unsafeFail(String site, Throwable t) {
        if (UNSAFE_FAILED.add(site)) {
            log("[SanctuaryAgent] UNSAFE-REFLECT-FAILED " + site + ": " + t);
        }
    }

    // ------------------------------------------------------------------ 容器结构写门（2026-11-21）
    //
    // 对手（秘法涡流 0.7.10 的 Purge 系）已经不再只调 Entity 上的方法：
    //   SuperClear.removeWhere → Iterator.remove（已门）/ Unsafe.putObject(backingArray, ...)
    //   GhostPurge             → Array.set(array, i, null)
    // 这些调用的 receiver 是 **装实体的容器/数组**，不是实体本身，isProtected(target) 判不出来。
    // 通用判据只有一条：这个写会不会让受保护实体从容器里消失。

    private static boolean containerHoldsProtected(Object container) {
        if (container == null) {
            return false;
        }
        if (container instanceof Object[] array) {
            for (Object value : array) {
                if (protectedKey(value)) {
                    return true;
                }
            }
            return false;
        }
        return containsProtected(container);
    }

    private static boolean denyContainerWrite(Object container, Object value, String site) {
        if (trusted()) {
            return false;
        }
        // 2026-11-26 自保：Unsafe 写静态字段时 receiver 是 Class 对象（staticFieldBase）。
        // 外来代码改写我们自己的判定状态（PROTECTED / SEALED_HEALTH / 各种表）一律拒绝。
        if (container instanceof Class<?> owner && isOwnState(owner)) {
            fieldDenied++;
            if (verbose && fieldDenied <= 80) {
                log("[SanctuaryAgent] OWN-STATE-DENIED " + site + " class=" + owner.getName());
            }
            return true;
        }
        boolean deny;
        if (value != null) {
            deny = isProtected(value) || isProtectedDataItem(value);
        } else {
            deny = containerHoldsProtected(container);
        }
        if (deny) {
            fieldDenied++;
            if (verbose && fieldDenied <= 80) {
                log("[SanctuaryAgent] CONTAINER-WRITE-DENIED " + site + " container="
                        + (container == null ? "null" : container.getClass().getName())
                        + " value=" + value);
            }
            Quarantine.strike("container:" + site);
        }
        return deny;
    }

    /** {@code java.lang.reflect.Array.set} 的落地门：数组元素被置 null 也算"抹掉引用"。 */
    public static void arraySet(Object array, int index, Object value) {
        if (denyContainerWrite(array, value, "Array.set")) {
            return;
        }
        try {
            java.lang.reflect.Array.set(array, index, value);
        } catch (Throwable t) {
            fail("Array.set", t);
        }
    }

    // ------------------------------------------------------------------ Instrumentation 协议门（2026-11-21）
    //
    // 对手拿到的是同一个 Instrumentation 单例，三条路任意一条成立，我们在 /mods/ 类上打的
    // 字节码门就**静默消失**（日志仍打印旧行，但拦截全放行）：
    //   removeTransformer(...)   → 把我们的 ClassFileTransformer 从链上摘掉；
    //   addTransformer(t, ...)   → 叠一个用对手字节覆盖我们补丁的 transformer；
    //   redefineClasses(...)     → RedefineClasses 按规范**不重跑** ClassFileTransformer。
    // 通用判据：mod 类在运行时不得改动 JVM 的转换协议；redefine 一律拒绝。

    private static final java.util.Set<String> INSTRUMENT_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void instrumentDenied(String site) {
        fieldDenied++;
        log("[SanctuaryAgent] INSTRUMENT-DENIED " + site);
    }

    public static void instrumentAdd(Object inst, Object transformer, String site) {
        instrumentDenied(site + " addTransformer");
    }

    public static void instrumentAddRetransform(Object inst, Object transformer, boolean canRetransform, String site) {
        instrumentDenied(site + " addTransformer(canRetransform=" + canRetransform + ")");
    }

    public static boolean instrumentRemove(Object inst, Object transformer, String site) {
        instrumentDenied(site + " removeTransformer");
        // 摘我们的 transformer 是"拆防御"，第一次就贴标签。
        // addTransformer 不贴：那是别人自己的插桩，贴了会误伤正常 mod。
        Quarantine.strike("instrument:removeTransformer");
        return false;
    }

    public static void instrumentRedefine(Object inst, Object definitions, String site) {
        instrumentDenied(site + " redefineClasses");
        Quarantine.strike("instrument:redefineClasses");
    }

    /** retransform 会重跑我们自己的 transformer，等于帮我们重打补丁：记录后照常转发。 */
    public static void instrumentRetransform(Object inst, Object classes, String site) {
        if (verbose && INSTRUMENT_SEEN.add(site)) {
            log("[SanctuaryAgent] instrument retransform seen " + site);
        }
        try {
            Class<?> iface = Class.forName("java.lang.instrument.Instrumentation");
            iface.getMethod("retransformClasses", Class[].class).invoke(inst, classes);
        } catch (Throwable t) {
            if (INSTRUMENT_SEEN.add(site + "!")) {
                log("[SanctuaryAgent] instrument retransform failed " + site + ": " + t);
            }
        }
    }

    // ------------------------------------------------------------------ 实体读侧权威（2026-11-22）
    //
    // 参考 super-steve：血量放自己的存储、getHealth 读自己的、setHealth 空实现，外部怎么写都伤不到它。
    // 傀儡不是我们的实体，但**方法体可以由我们接管** —— agent 的整方法体替换在 retransform 阶段
    // 最后应用，优先级高于任何 @Inject（toaru 的 GungnirLivingEntityMixin 用 Integer.MAX_VALUE 也没用，
    // 因为我们不注入、我们重写整个方法体）。
    //
    // 只接管四个方法体 + 一个字段：
    //   LivingEntity#getHealth()F        → healthOrRaw
    //   LivingEntity#isAlive()Z          → aliveOrRaw
    //   LivingEntity#isDeadOrDying()Z    → deadOrDyingOrRaw
    //   LivingEntity#setHealth(F)V       → setHealthGuarded
    //   LivingEntity.f_20916_ (health)   → putFloat 门
    //
    // 判据仍然只有"是不是受保护傀儡"，不看任何对手名字。

    private static final java.util.Map<Class<?>, Boolean> GOLEM_CLASS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Class<?>, java.lang.reflect.Field> HEALTH_FIELDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Class<?>, java.lang.reflect.Field> UUID_FIELDS = new java.util.concurrent.ConcurrentHashMap<>();

    /** 只有 Modular Golems 谱系才可能进入保护判定；其它实体一次 map 查询就放行。 */
    private static boolean looksGolem(Object entity) {
        Class<?> type = entity.getClass();
        Boolean cached = GOLEM_CLASS.get(type);
        if (cached != null) {
            return cached;
        }
        boolean hit = false;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().startsWith("dev.xkmc.modulargolems.")) {
                hit = true;
                break;
            }
        }
        GOLEM_CLASS.put(type, hit);
        return hit;
    }

    private static java.lang.reflect.Field findField(Class<?> type, String... names) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (String name : names) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 读 raw health 字段；这是唯一可信的数值来源（外部写被 setHealthGuarded / 字段门挡住）。 */
    // ---- DataItem 血量读写（1.20.1 的权威位置）----
    //
    // 2026-11-22：1.20.1 的 LivingEntity 没有 health 字段（f_20916_ 是 int）。
    // 真正的血量在 SynchedEntityData.get(f_20961_)。之前 rawHealth 反射找字段永远返回 0，
    // 一旦 bodyGuard 判定放宽就会把全场血量读成 0（10:56 那次「你死了」就是这么来的）。

    private static final java.util.Map<ClassLoader, Object> HEALTH_ACCESSORS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Object healthAccessor(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        if (loader == null) {
            return null;
        }
        Object cached = HEALTH_ACCESSORS.get(loader);
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> living = Class.forName("net.minecraft.world.entity.LivingEntity", false, loader);
            java.lang.reflect.Field f = living.getDeclaredField("f_20961_");
            f.setAccessible(true);
            Object accessor = f.get(null);
            if (accessor != null) {
                HEALTH_ACCESSORS.put(loader, accessor);
            }
            return accessor;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object entityData(Object entity) {
        for (String name : new String[]{"m_20088_", "getEntityData"}) {
            try {
                java.lang.reflect.Method m = entity.getClass().getMethod(name);
                m.setAccessible(true);
                return m.invoke(entity);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static float dataItemHealth(Object entity) {
        try {
            Object accessor = healthAccessor(entity.getClass());
            Object data = entityData(entity);
            if (accessor == null || data == null) {
                return Float.NaN;
            }
            Class<?> accessorType = accessor.getClass();
            for (String name : new String[]{"m_135370_", "get"}) {
                try {
                    java.lang.reflect.Method get = data.getClass().getMethod(name, accessorType);
                    get.setAccessible(true);
                    Object value = get.invoke(data, accessor);
                    return value instanceof Number n ? n.floatValue() : Float.NaN;
                } catch (NoSuchMethodException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return Float.NaN;
    }

    private static void writeDataItemHealth(Object entity, float value) {
        try {
            Object accessor = healthAccessor(entity.getClass());
            Object data = entityData(entity);
            if (accessor == null || data == null) {
                return;
            }
            Class<?> accessorType = accessor.getClass();
            for (String name : new String[]{"m_135381_", "set"}) {
                try {
                    java.lang.reflect.Method set = data.getClass().getMethod(name, accessorType, Object.class);
                    set.setAccessible(true);
                    set.invoke(data, accessor, value);
                    return;
                } catch (NoSuchMethodException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static float rawHealth(Object entity) {
        if (entity == null) {
            return 0.0F;
        }
        float item = dataItemHealth(entity);
        if (Float.isFinite(item)) {
            return item;
        }
        Class<?> type = entity.getClass();
        try {
            java.lang.reflect.Field f = HEALTH_FIELDS.get(type);
            if (f == null) {
                f = findField(type, "health");
                if (f == null) {
                    return 0.0F;
                }
                HEALTH_FIELDS.put(type, f);
            }
            return f.getFloat(entity);
        } catch (Throwable t) {
            return 0.0F;
        }
    }

    private static void writeRawHealth(Object entity, float value) {
        if (entity == null) {
            return;
        }
        writeDataItemHealth(entity, value);
        Class<?> type = entity.getClass();
        try {
            java.lang.reflect.Field f = HEALTH_FIELDS.get(type);
            if (f == null) {
                f = findField(type, "health");
                if (f == null) {
                    return;
                }
                HEALTH_FIELDS.put(type, f);
            }
            f.setFloat(entity, value);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 调用栈里有没有"权威侧"的帧。
     *
     * <p>2026-11-22：原来只认 {@code a_silly_cat.golems_arsenal.}，结果宿主
     * （Modular Golems 自己）给傀儡回血时也被 {@code setHealthGuarded} 拒掉 ——
     * 日志里 {@code HEALTH-WRITE-DENIED amount=666.0/100.0} 反复刷就是这个误杀。
     * 宿主包和我们的包一样属于权威侧。</p>
     */
    private static boolean callerIsHost() {
        try {
            return STACK.walk(frames -> frames.limit(24)
                    .anyMatch(f -> {
                        String cn = f.getClassName();
                        return cn.startsWith("a_silly_cat.golems_arsenal.")
                                || cn.startsWith("dev.xkmc.modulargolems.")
                                || cn.startsWith("dev.xkmc.l2");
                    }));
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 四个被替换的方法体 ----

    /** 密封血量：受保护傀儡的唯一真相，由 mod 侧每 tick 推进（HealthLedger 的 expected）。
     *  raw {@code f_20916_} 只当投影 —— toaru / AV 把 raw 写成 0 也读不到 0。 */
    private static final java.util.Map<java.util.UUID, Float> SEALED_HEALTH = new java.util.concurrent.ConcurrentHashMap<>();

    public static void sealHealth(java.util.UUID uuid, float value) {
        if (uuid == null || !Float.isFinite(value)) {
            return;
        }
        SEALED_HEALTH.put(uuid, value);
    }

    public static void forgetSealedHealth(java.util.UUID uuid) {
        if (uuid != null) {
            SEALED_HEALTH.remove(uuid);
        }
    }

    private static java.util.UUID uuidOf(Object entity) {
        if (entity == null) {
            return null;
        }
        Class<?> type = entity.getClass();
        try {
            java.lang.reflect.Field f = UUID_FIELDS.get(type);
            if (f == null) {
                f = findField(type, "f_19820_", "uuid");
                if (f == null) {
                    return null;
                }
                UUID_FIELDS.put(type, f);
            }
            Object id = f.get(entity);
            return id instanceof java.util.UUID uuid ? uuid : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isProtectedEntityFast(Object entity) {
        if (entity == null || !looksGolem(entity)) {
            return false;
        }
        java.util.UUID uuid = uuidOf(entity);
        return uuid != null && isProtectedId(uuid);
    }

    /**
     * 方法体前置门的判据：受保护 **且** 密封表里已经有值。
     *
     * <p>2026-11-22：原来还要求 {@code SEALED_HEALTH.containsKey(uuid)}。一旦 mod 侧没来得及推
     * （`Anchor.LIVE` 为空、或在第一次 tick 之前就被处决），这里恒 false，整条 bodyGuard 变成摆设。
     * 现在只要求"是受保护傀儡"；密封值缺失时由 {@link #healthOrRaw} 首次读取即锁定。</p>
     */
    public static boolean isSealed(Object entity) {
        if (entity == null || !looksGolem(entity)) {
            return false;
        }
        java.util.UUID uuid = uuidOf(entity);
        if (uuid != null && isProtectedId(uuid)) {
            return true;
        }
        // 兜底：身份轮换 / attach 时序会让 PROTECTED 和实体当前 UUID 短暂对不上。
        // 只要它确实是"有主的傀儡"，读侧就接管 —— 密封值缺失时首次读取会回填 raw，
        // 语义等价于原版，不会把血读成 0。
        return isOwnedGolem(entity);
    }

    /** {@code LivingEntity#getHealth()F} 的新方法体。 */
    /* --------------------------------------------------- 假曲线（decoy，2026-11-24） */

    /**
     * 每只受保护实体「最后一次被攻击」的时间戳。
     *
     * <p>用来制造一条假的血量下降曲线：攻击方打完读一下，看到的是
     * 「666 → 500 → 200 → 0」，它会以为伤害生效了、目标快死了。
     * 真实值（{@link #SEALED_HEALTH}）一动不动。</p>
     *
     * <p>这样做的前提是生死判定不吃这条曲线 —— {@link #aliveOrRaw} /
     * {@link #deadOrDyingOrRaw} 对密封实体直接短路，不看血量。</p>
     */
    private static final java.util.Map<java.util.UUID, Long> ATTACK_CLOCK =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 假曲线的总时长；窗口外返回真值。 */
    private static final long DECOY_WINDOW_MS = 3000L;
    /**
     * 曲线下限比例。
     *
     * <p>2026-11-24 改：原来最后 400ms 直接返回 0，本意是骗攻击方"打死了"。
     * 但 {@code getHealth} 只有一个出口 —— 玩家血条读的也是它。攻击持续时
     * converge 每 0.5 秒重新 markAttacked，时钟永远在窗口内，于是玩家看到
     * 血条一直是空的，以为傀儡要死。
     *
     * <p>现在曲线只降到 15%，不再到 0：攻击方仍然看到"血量在掉"，玩家也仍然
     * 看到"还有一点血"。真实值（{@code SEALED_HEALTH}）始终不变。</p>
     */
    private static final float DECOY_FLOOR = 0.15F;

    /** 同一实体在这个间隔内只重置一次时钟，避免攻击持续时时钟永远刷新。 */
    private static final long MARK_THROTTLE_MS = 400L;

    private static final java.util.concurrent.atomic.AtomicLong DECOY_HITS =
            new java.util.concurrent.atomic.AtomicLong();

    /** mod 侧在 hurt 事件或 converge 检测到 raw 下降时调一次。 */
    public static void markAttacked(Object entity) {
        java.util.UUID id = uuidOf(entity);
        if (id == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = ATTACK_CLOCK.get(id);
        if (prev != null && now - prev < MARK_THROTTLE_MS) {
            return;
        }
        ATTACK_CLOCK.put(id, now);
    }

    public static void forgetAttackClock(java.util.UUID id) {
        if (id != null) {
            ATTACK_CLOCK.remove(id);
        }
    }

    /** 窗口内返回衰减曲线，窗口外返回真值。 */
    private static float decoy(java.util.UUID id, float real) {
        Long since0 = ATTACK_CLOCK.get(id);
        if (since0 == null) {
            return real;
        }
        long since = System.currentTimeMillis() - since0;
        if (since < 0L) {
            return real;
        }
        if (since > DECOY_WINDOW_MS) {
            ATTACK_CLOCK.remove(id);
            return real;
        }
        DECOY_HITS.incrementAndGet();
        float t = (float) since / (float) DECOY_WINDOW_MS;      // 0 → 1
        float ratio = 1.0F - t;
        if (ratio < DECOY_FLOOR) {
            ratio = DECOY_FLOOR + (ratio * 0.05F);              // 触底后极小幅度继续降
            if (ratio < 0.05F) {
                ratio = 0.05F;
            }
        }
        return Math.max(0.0F, real * ratio);
    }

    public static String decoyStatus() {
        return "decoy{tracked=" + ATTACK_CLOCK.size() + " hits=" + DECOY_HITS.get() + "}";
    }

    public static float healthOrRaw(Object entity) {
        if (entity == null) {
            return 0.0F;
        }
        java.util.UUID uuid = uuidOf(entity);
        if (uuid != null) {
            Float sealed = SEALED_HEALTH.get(uuid);
            if (sealed != null) {
                return decoy(uuid, Math.max(0.0F, sealed));
            }
        }
        float raw = rawHealth(entity);
        // 首次读取即锁定：之后任何人（toaru 的 toaru$forceZeroHealth、AV 的 entityDataModify）
        // 把 DataItem 写成 0 都不会被读出来。
        if (uuid != null && Float.isFinite(raw)) {
            SEALED_HEALTH.put(uuid, raw);
        }
        return raw;
    }

    /** {@code LivingEntity#isAlive()Z} 的新方法体。 */
    public static boolean aliveOrRaw(Object entity) {
        if (entity == null) {
            return false;
        }
        /*
         * 2026-11-24：密封实体永远活着，不看血量。
         *
         * 不能写成 healthOrRaw(entity) > 0 —— 那是旧实现，会让 decoy 返回的 0
         * 把傀儡判成死亡。生死判定必须走真值，而密封实体的真值就是"活着"。
         */
        if (isSealed(entity)) {
            return true;
        }
        return healthOrRaw(entity) > 0.0F;
    }

    /** {@code LivingEntity#isDeadOrDying()Z} 的新方法体。 */
    public static boolean deadOrDyingOrRaw(Object entity) {
        if (entity == null) {
            return true;
        }
        // 同上：密封实体永远不会死，decoy 不能影响这一条
        if (isSealed(entity)) {
            return false;
        }
        return healthOrRaw(entity) <= 0.0F;
    }



    /**
     * {@code LivingEntity#setHealth(F)V} 的新方法体。
     *
     * <p>受保护傀儡只接受我们自己的写入（宿主帧），外部一律丢弃 —— toaru 的
     * {@code target.m_21153_(0.0F)}、AV 的反射 setHealth 都落在这里被吃掉。</p>
     */
    public static void setHealthGuarded(Object entity, float amount) {
        if (entity == null) {
            return;
        }
        if (!isSealed(entity)) {
            writeRawHealth(entity, amount);
            return;
        }
        if (trusted() || callerIsHost()) {
            // 宿主自己改血：同时更新密封值和 DataItem，读侧立刻一致。
            java.util.UUID id = uuidOf(entity);
            if (id != null && Float.isFinite(amount)) {
                SEALED_HEALTH.put(id, amount);
            }
            writeRawHealth(entity, amount);
            return;
        }
        fieldDenied++;
        if (verbose && fieldDenied <= 80) {
            log("[SanctuaryAgent] HEALTH-WRITE-DENIED amount=" + amount
                    + " uuid=" + String.valueOf(uuidOf(entity))
                    + " caller=" + callerName());
        }
    }

    /** 栈上第一个非 JDK 帧的类名，用于诊断"谁在写"。 */
    private static String callerName() {
        try {
            return STACK.walk(frames -> frames.limit(24)
                    .map(StackWalker.StackFrame::getClassName)
                    .filter(n -> !n.startsWith("java.")
                            && !n.startsWith("jdk.")
                            && !n.startsWith("sun.")
                            && !n.startsWith("sanctuary.agent.GuardRuntime"))
                    .findFirst()
                    .orElse("-"));
        } catch (Throwable t) {
            return "-";
        }
    }

    public static void unsafePutObject(Object unsafe, Object target, long offset, Object value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        if (denyContainerWrite(target, value, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, Object.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutInt(Object unsafe, Object target, long offset, int value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, int.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutLong(Object unsafe, Object target, long offset, long value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, long.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutFloat(Object unsafe, Object target, long offset, float value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, float.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutDouble(Object unsafe, Object target, long offset, double value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, double.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutBoolean(Object unsafe, Object target, long offset, boolean value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, boolean.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutByte(Object unsafe, Object target, long offset, byte value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, byte.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutShort(Object unsafe, Object target, long offset, short value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, short.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static void unsafePutChar(Object unsafe, Object target, long offset, char value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return;
        try {
            unsafeMethod(unsafe, method, Object.class, long.class, char.class)
                    .invoke(unsafe, target, offset, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
        }
    }

    public static boolean unsafeCompareAndSwapObject(Object unsafe, Object target, long offset,
                                                     Object expected, Object value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return false;
        try {
            return (boolean) unsafeMethod(unsafe, method, Object.class, long.class, Object.class, Object.class)
                    .invoke(unsafe, target, offset, expected, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
            return false;
        }
    }

    public static boolean unsafeCompareAndSwapInt(Object unsafe, Object target, long offset,
                                                  int expected, int value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return false;
        try {
            return (boolean) unsafeMethod(unsafe, method, Object.class, long.class, int.class, int.class)
                    .invoke(unsafe, target, offset, expected, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
            return false;
        }
    }

    public static boolean unsafeCompareAndSwapLong(Object unsafe, Object target, long offset,
                                                   long expected, long value, String method) {
        if (denyUnsafe(target, "Unsafe." + method)) return false;
        try {
            return (boolean) unsafeMethod(unsafe, method, Object.class, long.class, long.class, long.class)
                    .invoke(unsafe, target, offset, expected, value);
        } catch (Throwable t) {
            unsafeFail("Unsafe." + method, t);
            return false;
        }
    }

    private static boolean denyVarHandle(Object[] args, String site) {
        if (args == null || args.length == 0 || trusted()) {
            return false;
        }
        Object target = args[0];
        if (target == null) {
            return false;
        }
        try {
            if (isProtected(target) || isProtectedDataItem(target) || containsProtected(target)) {
                fieldDenied++;
                if (verbose && fieldDenied <= 80) {
                    log("[SanctuaryAgent] VARHANDLE-DENIED " + site + " target="
                            + target.getClass().getName());
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void varHandleSet(Object handle, Object[] args, String method) {
        if (denyVarHandle(args, "VarHandle." + method)) return;
        try {
            java.lang.reflect.Method m = handle.getClass().getMethod(method, Object[].class);
            m.invoke(handle, (Object) args);
        } catch (Throwable t) {
            unsafeFail("VarHandle." + method, t);
        }
    }

    public static boolean varHandleCompareAndSet(Object handle, Object[] args, String method) {
        if (denyVarHandle(args, "VarHandle." + method)) return false;
        try {
            java.lang.reflect.Method m = handle.getClass().getMethod(method, Object[].class);
            return (boolean) m.invoke(handle, (Object) args);
        } catch (Throwable t) {
            unsafeFail("VarHandle." + method, t);
            return false;
        }
    }

    public static Object varHandleGetAndSet(Object handle, Object[] args, String method) {
        if (denyVarHandle(args, "VarHandle." + method)) return null;
        try {
            java.lang.reflect.Method m = handle.getClass().getMethod(method, Object[].class);
            return m.invoke(handle, (Object) args);
        } catch (Throwable t) {
            unsafeFail("VarHandle." + method, t);
            return null;
        }
    }

    private static boolean denyReflect(java.lang.reflect.Field field, Object target, Object value) {
        if (field == null || trusted()) {
            return false;
        }
        // 2026-11-26 自保：外来反射写我们自己的状态（静态表 / 判定开关）一律拒绝。
        // 放在 target==null 之前：静态字段的 target 就是 null，原来的早退会漏掉这一整类写入。
        if (isOwnState(field.getDeclaringClass())) {
            fieldDenied++;
            if (verbose && fieldDenied <= 80) {
                log("[SanctuaryAgent] OWN-STATE-REFLECT-DENIED " + field.getDeclaringClass().getName()
                        + "." + field.getName() + " value=" + value);
            }
            Quarantine.strike("own-state:" + field.getName());
            return true;
        }
        if (target == null) {
            return false;
        }
        String name = field.getName();
        if (isContainerField(name)) {
            if (containsProtected(target)) {
                fieldDenied++;
                if (verbose && fieldDenied <= 40) {
                    log("[SanctuaryAgent] FIELD-DENIED " + name + " containerReplace target="
                            + target.getClass().getName());
                }
                Quarantine.strike("reflect-container:" + name);
                return true;
            }
            return false;
        }
        if (!isCriticalField(name)) {
            return false;
        }
        if ("f_135391_".equals(name) && isProtectedDataItem(target)) {
            fieldDenied++;
            if (verbose && fieldDenied <= 40) {
                log("[SanctuaryAgent] FIELD-DENIED f_135391_ dataItem value=" + value);
            }
            Quarantine.strike("reflect-dataitem:" + name);
            return true;
        }
        Object entity = "f_135391_".equals(name) ? entityOfData(target) : target;
        if (entity == null || !isExempt(entity)) {
            return false;
        }
        fieldDenied++;
        Quarantine.strike("reflect-field:" + name);
        if (verbose && fieldDenied <= 40) {
            log("[SanctuaryAgent] FIELD-DENIED " + name + " target=" + invoke(entity, "getUUID")
                    + " value=" + value);
        }
        return true;
    }

    private static boolean isCriticalField(String name) {
        return "f_146795_".equals(name) || "f_146801_".equals(name)
                || "isAddedToWorld".equals(name) || "f_135391_".equals(name)
                || "f_19820_".equals(name) || "f_19825_".equals(name)
                || "f_19826_".equals(name) || "f_185933_".equals(name)
                || "canUpdate".equals(name);
    }

    /** DataItem 没有反向指针；由 mod 在注册/对账时把受保护傀儡的 DATA_HEALTH 项推过来。 */
    private static final java.util.Set<Object> PROTECTED_DATA_ITEMS =
            java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    public static void protectDataItem(Object item) {
        if (item != null) {
            PROTECTED_DATA_ITEMS.add(item);
        }
    }

    /** 2026-12-01：受保护实体离开世界时注销，避免身份集无限增长。 */
    public static void forgetDataItem(Object item) {
        if (item != null) {
            PROTECTED_DATA_ITEMS.remove(item);
        }
    }

    public static int protectedDataItemCount() {
        return PROTECTED_DATA_ITEMS.size();
    }

    private static boolean isProtectedDataItem(Object item) {
        return item != null && PROTECTED_DATA_ITEMS.contains(item);
    }

    // ---- 字段级直写门（2026-12-01） ----
    //
    // DataItemFieldGate 把 DataItem.f_135391_ 的 PUTFIELD 换成 writeDataItemValue(...)。
    // 判据只拦"已登记血格 + 值在下降"：上升/治疗照写；我们自己的修复走反射，不经过这里。
    private static final sun.misc.Unsafe UNSAFE = resolveUnsafe();
    private static volatile long DATA_ITEM_OFFSET = -1;
    private static long dataItemDenied;

    private static sun.misc.Unsafe resolveUnsafe() {
        try {
            return sun.misc.Unsafe.getUnsafe();
        } catch (Throwable t) {
            try {
                java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                return (sun.misc.Unsafe) f.get(null);
            } catch (Throwable t2) {
                return null;
            }
        }
    }

    /** agent 启动时把 DataItem#f_135391_ 的偏移交给门（bootstrap 层自己看不到原版类）。 */
    public static void setDataItemField(java.lang.reflect.Field field) {
        try {
            if (field != null && UNSAFE != null) {
                DATA_ITEM_OFFSET = UNSAFE.objectFieldOffset(field);
                log("[SanctuaryAgent] dataitem field offset=" + DATA_ITEM_OFFSET);
            }
        } catch (Throwable t) {
            log("[SanctuaryAgent] dataitem field offset failed: " + t);
        }
    }

    public static long dataItemDenied() {
        return dataItemDenied;
    }

    /** 字段偏移是否已经拿到（-1 = 还没）。 */
    public static long dataItemOffset() {
        return DATA_ITEM_OFFSET;
    }

    // ---- 字段门计数（2026-12-01）：只记技术事实，不含任何 mod 身份 ----
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> GATE_COUNTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 2026-12-10：字段门是否真的套上过（给"最高风险层"做前置检查）。 */
    public static boolean gateApplied() {
        java.util.concurrent.atomic.AtomicLong n = GATE_COUNTS.get("APPLIED");
        return n != null && n.get() > 0L;
    }

    /** native 层是否已安装（读已有的 diag 字符串，不额外依赖 NativeLoader）。 */
    public static boolean nativeOn() {
        try {
            return nativeDiag().contains("native=on");
        } catch (Throwable t) {
            return false;
        }
    }

    public static void noteGate(String kind) {
        if (kind == null) {
            return;
        }
        GATE_COUNTS.computeIfAbsent(kind, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
    }

    public static String gateLine() {
        if (GATE_COUNTS.isEmpty()) {
            return "gate{applied=0 still=0 reapplied=0}";
        }
        StringBuilder sb = new StringBuilder("gate{");
        boolean first = true;
        for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : GATE_COUNTS.entrySet()) {
            if (!first) {
                sb.append(' ');
            }
            sb.append(e.getKey().toLowerCase(java.util.Locale.ROOT)).append('=').append(e.getValue().get());
            first = false;
        }
        return sb.append('}').toString();
    }

    // ---- 卡死取证（2026-12-01） ----
    //
    // 21:19 那一局"卡死"没留下任何线程栈：agent 日志被缓冲、游戏也没崩到 hs_err。
    // 这里让 mod 每 tick 打一次心跳；watchdog 线程发现超过 10 秒没有心跳，
    // 就把所有线程栈写进 agent 日志（立即 flush），下次卡死至少有现场。
    private static volatile long LAST_SERVER_TICK = 0L;
    private static volatile long STALL_DUMPS = 0L;

    public static void noteServerTick() {
        LAST_SERVER_TICK = System.currentTimeMillis();
    }

    public static long lastServerTick() {
        return LAST_SERVER_TICK;
    }

    public static long stallDumps() {
        return STALL_DUMPS;
    }

    /** 把当前所有线程栈写进日志；调用方负责限流。 */
    public static void dumpAllThreads(String reason) {
        STALL_DUMPS++;
        log("[SanctuaryAgent] STALL-DUMP #" + STALL_DUMPS + " reason=" + reason
                + " lastTickAgeMs=" + (LAST_SERVER_TICK == 0 ? -1 : System.currentTimeMillis() - LAST_SERVER_TICK));
        try {
            java.util.Map<Thread, StackTraceElement[]> traces = Thread.getAllStackTraces();
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : traces.entrySet()) {
                Thread t = e.getKey();
                StringBuilder sb = new StringBuilder();
                sb.append("[SanctuaryAgent] STALL-THREAD \"").append(t.getName())
                        .append("\" state=").append(t.getState())
                        .append(" daemon=").append(t.isDaemon());
                log(sb.toString());
                for (StackTraceElement frame : e.getValue()) {
                    log("[SanctuaryAgent]     at " + frame);
                }
            }
        } catch (Throwable t) {
            log("[SanctuaryAgent] STALL-DUMP failed: " + t);
        }
    }

    /**
     * PUTFIELD 替身（栈序 [objectref, value] → 参数 (item, value)）。
     *
     * @param item  DataItem 实例
     * @param value 即将写入的 boxed Float（泛型擦除后是 Object）
     */
    /** 2026-12-04：mod 批准了一次正常伤害后，给这个血格开一个短写窗口。 */
    private static final java.util.Map<Object, Long> ALLOWED_WRITES =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static void allowWrite(Object item, long ttlMs) {
        if (item != null) {
            ALLOWED_WRITES.put(item, System.currentTimeMillis() + Math.max(0L, ttlMs));
        }
    }

    public static void writeDataItemValue(Object item, Object value) {
        if (item == null) {
            return;
        }
        long offset = DATA_ITEM_OFFSET;
        sun.misc.Unsafe unsafe = UNSAFE;
        if (offset < 0 || unsafe == null) {
            return;
        }
        try {
            Long expiry = ALLOWED_WRITES.get(item);
            if (expiry != null && expiry > System.currentTimeMillis()) {
                // 正常伤害窗口：这次下降是"打出来的"，放行。
                unsafe.putObject(item, offset, value);
                return;
            }
            if (!trusted() && value instanceof Float next && isProtectedDataItem(item)) {
                Object current = unsafe.getObject(item, offset);
                float now = current instanceof Float f ? f : 0.0F;
                if (next < now) {
                    dataItemDenied++;
                    if (verbose && dataItemDenied <= 20) {
                        log("[SanctuaryAgent] DATAITEM-DENIED " + now + " -> " + next
                                + " n=" + dataItemDenied);
                    }
                    return;
                }
            }
            unsafe.putObject(item, offset, value);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isContainerField(String name) {
        return "f_156807_".equals(name) || "f_156808_".equals(name)
                || "f_157491_".equals(name) || "f_156852_".equals(name)
                || "f_13527_".equals(name) || "f_13529_".equals(name)
                || "f_156903_".equals(name) || "f_156904_".equals(name)
                || "f_156905_".equals(name) || "f_140150_".equals(name);
    }

    // ------------------------------------------------------------------ 记录拒绝（2026-11-30）
    //
    // 墓碑/死亡名单/去重表的技术形状只有一个：把我们的 UUID（或实体）写进一个
    // Map/Collection（Map<UUID,Boolean> DEAD、Set<UUID> ERASED、List<Entity> PENDING）。
    // 判定放在写入点，看的是"值是不是我们的"，与 mod 名无关。
    // 默认只记录（RECORD-SEEN），-Dsanctuary.record.deny=true 时才丢弃写入。

    private static final java.util.concurrent.atomic.AtomicLong RECORD_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong RECORD_DENIED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final boolean RECORD_DENY =
            Boolean.parseBoolean(System.getProperty("sanctuary.record.deny", "false"));

    public static long recordSeen() {
        return RECORD_SEEN.get();
    }

    public static long recordDenied() {
        return RECORD_DENIED.get();
    }

    private static boolean isOurRecord(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof java.util.UUID uuid) {
            return isProtectedId(uuid);
        }
        try {
            return isProtectedEntity(value);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void noteRecord(String site, Object key, boolean denied) {
        long seen = RECORD_SEEN.incrementAndGet();
        if (denied) {
            RECORD_DENIED.incrementAndGet();
        }
        if (verbose && (seen <= 20 || seen % 200 == 0)) {
            log("[SanctuaryAgent] RECORD-" + (denied ? "DENIED " : "SEEN ") + site + " key=" + key);
        }
    }

    /** Map.put 的替身。 */
    public static Object mapPut(Object map, Object key, Object value) {
        if (map == null) {
            return null;
        }
        try {
            boolean ours = isOurRecord(key) || isOurRecord(value);
            if (ours && !trusted() && !clientUnloadFrame()) {
                if (RECORD_DENY) {
                    noteRecord("map.put", key, true);
                    return null;
                }
                noteRecord("map.put", key, false);
            }
            @SuppressWarnings({"rawtypes", "unchecked"})
            java.util.Map raw = (java.util.Map) map;
            return raw.put(key, value);
        } catch (Throwable t) {
            fail("Map.put", t);
            return null;
        }
    }

    /** Collection.add / Set.add / List.add 的替身。 */
    public static boolean collectionAdd(Object collection, Object value) {
        if (collection == null) {
            return false;
        }
        try {
            if (isOurRecord(value) && !trusted() && !clientUnloadFrame()) {
                if (RECORD_DENY) {
                    noteRecord("collection.add", value, true);
                    return false;
                }
                noteRecord("collection.add", value, false);
            }
            @SuppressWarnings({"rawtypes", "unchecked"})
            java.util.Collection raw = (java.util.Collection) collection;
            return raw.add(value);
        } catch (Throwable t) {
            fail("Collection.add", t);
            return false;
        }
    }

    public static Object mapRemove(Object map, Object key) {
        if (map == null) {
            return null;
        }
        if (!trusted() && !clientUnloadFrame() && protectedKey(key)) {
            fieldDenied++;
            if (verbose && fieldDenied <= 40) {
                log("[SanctuaryAgent] MAP-DENIED " + map.getClass().getName() + " key=" + key);
            }
            return null;
        }
        try {
            return ((java.util.Map<?, ?>) map).remove(key);
        } catch (Throwable t) {
            fail("Map.remove", t);
            return null;
        }
    }

    public static Object mapRemoveInt(Object map, int key) {
        if (map == null) {
            return null;
        }
        if (!trusted() && !clientUnloadFrame() && protectedKey(key)) {
            fieldDenied++;
            if (verbose && fieldDenied <= 40) {
                log("[SanctuaryAgent] MAP-DENIED " + map.getClass().getName() + " key=" + key);
            }
            return null;
        }
        try {
            return ((java.util.Map<?, ?>) map).remove(key);
        } catch (Throwable t) {
            fail("Map.remove(int)", t);
            return null;
        }
    }

    public static boolean mapRemoveIntBool(Object map, int key, Object value) {
        if (map == null) {
            return false;
        }
        if (!trusted() && !clientUnloadFrame() && protectedKey(key)) {
            fieldDenied++;
            return false;
        }
        try {
            return ((java.util.Map<?, ?>) map).remove(key, value);
        } catch (Throwable t) {
            fail("Map.remove(int,value)", t);
            return false;
        }
    }

    public static boolean collectionRemove(Object collection, Object value) {
        if (collection == null) {
            return false;
        }
        if (!trusted() && !clientUnloadFrame() && protectedKey(value)) {
            fieldDenied++;
            if (verbose && fieldDenied <= 40) {
                log("[SanctuaryAgent] COLLECTION-DENIED " + collection.getClass().getName() + " value=" + value);
            }
            return false;
        }
        try {
            return ((java.util.Collection<?>) collection).remove(value);
        } catch (Throwable t) {
            fail("Collection.remove", t);
            return false;
        }
    }

    public static void iteratorRemove(Object iterator) {
        if (iterator == null) {
            return;
        }
        if (!trusted() && !clientUnloadFrame()) {
            Object owner = iteratorOwner(iterator);
            if (owner != null && containsProtected(owner)) {
                fieldDenied++;
                if (verbose && fieldDenied <= 40) {
                    log("[SanctuaryAgent] ITERATOR-DENIED " + owner.getClass().getName());
                }
                return;
            }
        }
        try {
            ((java.util.Iterator<?>) iterator).remove();
        } catch (Throwable t) {
            fail("Iterator.remove", t);
        }
    }

    private static boolean protectedKey(Object key) {
        if (key == null) {
            return false;
        }
        if (key instanceof java.util.UUID uuid) {
            return isProtectedId(uuid);
        }
        if (key instanceof Integer id) {
            return isProtectedId(id);
        }
        return isExempt(key);
    }

    // ------------------------------------------------------------------ 客户端引擎卸载窗口（2026-11-21，用户批准）
    //
    // 为什么需要：客户端投影会把受保护实体从 ClientLevel 的容器里摘掉
    // （TransientEntitySectionManager / ClientLevel$EntityCallbacks）。容器门如果不区分
    // "谁在删"，这些正常卸载也会被拒 —— 实测就是
    //   COLLECTION-DENIED java.util.Collections$SetFromMap value=MetalGolemEntity[...]
    //   MAP-DENIED java.util.LinkedHashMap key=112
    // 结果是客户端实体卸不掉、容器只增不减。
    //
    // 判据只有引擎自己的帧，不看任何 mod 名：
    //   1) 当前线程是客户端主线程（"Render thread"）；服务端 "Server thread" 一律不放；
    //   2) 调用栈 14 帧内出现 ClientLevel / TransientEntitySectionManager / EntitySection 引擎帧。
    // 对手想白嫖这个窗口，得先让引擎把它自己的卸载流程当成调用者 —— 它做不到。

    private static final StackWalker STACK = StackWalker.getInstance();

    private static boolean clientUnloadFrame() {
        try {
            if (!Thread.currentThread().getName().startsWith("Render thread")) {
                return false;
            }
            return STACK.walk(frames -> frames.limit(14).anyMatch(f -> {
                String cn = f.getClassName();
                return cn.startsWith("net.minecraft.client.multiplayer.ClientLevel")
                        || cn.startsWith("net.minecraft.world.level.entity.TransientEntitySectionManager")
                        || cn.startsWith("net.minecraft.world.level.entity.EntitySection");
            }));
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isProtectedId(int id) {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> bridge = Class.forName("a_silly_cat.golems_arsenal.guard.sanctuary.AgentBridge", false, loader);
            Object value = bridge.getMethod("isProtectedId", int.class).invoke(null, id);
            return value instanceof Boolean b && b;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object iteratorOwner(Object iterator) {
        try {
            for (java.lang.reflect.Field f : iterator.getClass().getDeclaredFields()) {
                if (java.util.Collection.class.isAssignableFrom(f.getType())
                        || java.util.Map.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object value = f.get(iterator);
                    if (value != null) {
                        return value;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean containsProtected(Object container) {
        try {
            if (container instanceof java.util.Map<?, ?> map) {
                for (java.util.Map.Entry<?, ?> e : map.entrySet()) {
                    if (protectedKey(e.getKey()) || protectedKey(e.getValue())) {
                        return true;
                    }
                }
            } else if (container instanceof java.util.Collection<?> collection) {
                for (Object value : collection) {
                    if (protectedKey(value)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static java.lang.reflect.Method method(String site, Class<?> start, int argCount) throws Exception {
        String name = site.substring(site.lastIndexOf('.') + 1);
        String srg = SRG.get(name);
        String key = name + "#" + argCount + "@" + start.getName();
        java.lang.reflect.Method cached = METHOD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == argCount) {
                    m.setAccessible(true);
                    METHOD_CACHE.put(key, m);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(site);
    }
}