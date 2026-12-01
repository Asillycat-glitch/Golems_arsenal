package sanctuary.agent;

import java.lang.instrument.Instrumentation;
import java.util.Properties;

/**
 * Java agent entry point.
 *
 * <p>The agent is deliberately independent from the Forge mod: it runs in {@code premain}, gets
 * {@link Instrumentation} before modlauncher, and rewrites the "hard clear" entry points of
 * ArcaneVortex / toaru at class load. It does not use Mixin and does not touch the game classpath
 * at bootstrap time.</p>
 *
 * <p>Usage: {@code -javaagent:sanctuary-agent.jar}</p>
 */
public final class SanctuaryAgent {

    private static Instrumentation instrumentation;
    private static volatile boolean started;
    private static volatile Scrubber scrubber;
    private static volatile SanctuaryTransformer transformer;

    public static Scrubber scrubber() {
        return scrubber;
    }

    private SanctuaryAgent() {
    }

    public static void premain(String args, Instrumentation inst) {
        start(args, inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        try { appendBootstrapStub(inst); } catch (Throwable ignored) { }
        try { java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-entered.txt"), "entered " + java.time.LocalDateTime.now() + " pid=" + ProcessHandle.current().pid()); } catch (Throwable ignored) { }
        start(args, inst);
    }

    private static void start(String args, Instrumentation inst) {
        try {
            startUnsafe(args, inst);
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            GuardRuntime.log("[SanctuaryAgent] START-FAILED " + t);
            for (StackTraceElement e : t.getStackTrace()) {
                GuardRuntime.log("[SanctuaryAgent]   at " + e);
            }
        }
    }

    private static void startUnsafe(String args, Instrumentation inst) {
        
        if (!GuardRuntime.beginStart()) { GuardRuntime.log("[SanctuaryAgent] already started, skip"); return; }
instrumentation = inst;
        appendBootstrapStub(inst);
        if (!stubComplete()) {
            // 2026-12-01 事故：stub 少一个嵌套类时，armWatch/pushTargets/protect 全部半失效，
            // 看起来"装了"，实际门没开。这里宁可整体不启动，也不留半开状态。
            System.err.println("[SanctuaryAgent] STUB-INCOMPLETE: agent disabled");
            return;
        }
        Properties props = Config.load(args);
        GuardRuntime.init(props);
        // 2026-12-01：字段偏移不在这里解析 —— agent 线程的 loader 看不到 MC。
        // 改在 SanctuaryTransformer.transform 的 retransform 轮次里，用 classBeingRedefined 解析。
        scrubber = new Scrubber(inst, 2000);
        scrubber.start();
        GuardRuntime.log("[SanctuaryAgent] scrubber started");
        boolean patchObjects = "true".equalsIgnoreCase(
                props.getProperty("patch_object_returns", "false"));
        transformer = new SanctuaryTransformer(patchObjects);
        inst.addTransformer(transformer, true);
        // 2026-11-28锛欽DK 鍙嶅皠闂ㄧ敓鏁堬細Method/Field 鏃╁凡鍔犺浇锛屽繀椤昏鏄惧紡 retransform銆?
        try {
            java.util.List<java.lang.Class<?>> targets = new java.util.ArrayList<>();
            if (inst.isModifiableClass(java.lang.reflect.Method.class)) {
                targets.add(java.lang.reflect.Method.class);
            }
            if (inst.isModifiableClass(java.lang.reflect.Field.class)) {
                targets.add(java.lang.reflect.Field.class);
            }
            if (!targets.isEmpty()) {
                inst.retransformClasses(targets.toArray(new java.lang.Class<?>[0]));
                GuardRuntime.log("[SanctuaryAgent] jdk reflect gate installed on " + targets.size() + " class(es)");
            } else {
                GuardRuntime.log("[SanctuaryAgent] jdk reflect gate skipped: not modifiable");
            }
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] jdk reflect gate failed: " + t);
        }
        // 2026-11-23: pin ourselves to the head of the chain before every retransform
        TransformerPriority.bind(inst, transformer);
        // 2026-11-26: 行为标签 —— 被拒的越权方法会被换成空方法体，需要 Instrumentation 重打。
        // Quarantine 放在 bootstrap 层（GuardRuntime 要直接调用它），所以链头抢占用 Runnable 注入。
        Quarantine.bind(inst, TransformerPriority::pinToHead);
        // 2026-11-27（P1）：Java 改不动的类（native 定义 / 不可 modify）走 JVMTI redefine。
        Quarantine.bindNative(SanctuaryAgent::neuterBytes, SanctuaryAgent::nativeRedefine);
        // 2026-11-27（热修三）：自保修复也走同一条 JVMTI 通道，避免触发 AV 的 TailGuard burst。
        SelfGuard.bindNative(SanctuaryAgent::nativeRedefine);
        // attach 之前已经加载的外来类不会经过 transformer，必须补一次 retransform：
        // 顺带把那些类上已经应用的第三方 mixin 剥掉（mixin 是 launcher plugin，不是 transformer）。
        retransformHostile(inst);
        // 2026-11-22：LivingEntity 这类**原版**类在 attach 时早已加载过，不走 transformer
        // （也不在 TARGETS 里，retransformHostile 不会选中它）。方法体替换必须显式补一次，
        // 否则 toaru 的 @Inject(HEAD, MAX_VALUE) 永远压在我们头上。
        retransformBodyReplace(inst);
        // 把"可以开始周期重打了"的入口注册到 bootstrap 层的 GuardRuntime 上 —— mod 侧
        // 只能看到 GuardRuntime（bootstrap），看不到 SanctuaryAgent（系统类加载器）。
        GuardRuntime.setWatchStarter(SanctuaryAgent::armWatch);
        GuardRuntime.setTargetListener(SanctuaryAgent::armTargets);
        NativeLoader.installQuietly();
        startSelfGuard(inst);
        startStallWatch();
        // 2026-11-09：周期重打【不在这里】启动。加载期 retransform 会和类加载抢锁，
        // 而且 Entity/LivingEntity/DataItem 是 Mixin 大户，重定义会把所有 mod 的 mixin 一起剥掉。
        // 改成：只盯 AV 自己的 5 个类，并且由 mod 在 ServerStartedEvent 时调 armWatch() 启动。
        GuardRuntime.log("[SanctuaryAgent] installed (retransform="
                + inst.isRetransformClassesSupported() + ", patchObjectReturns=" + patchObjects + ")");
    }

    /**
     * 自保线程：每 30 秒给"自己的类"做一次体检 + 自愈。
     *
     * <p>体检的动作就是 {@code retransformClasses(ourClass)}：JVM 会把<b>当前</b>字节送进
     * {@link SanctuaryTransformer}，{@link SelfGuard#intercept} 发现和钉住的不一样就把旧的还回去。
     * 所以"主动 retransform"既是探测也是修复，不需要额外的比对通道。</p>
     *
     * <p>线程被 interrupt 时不退出——退出就等于自保失效。daemon 线程随 JVM 结束。</p>
     */
    private static void startSelfGuard(Instrumentation inst) {
        if (!SelfGuard.enabled()) {
            GuardRuntime.log("[SanctuaryAgent] selfpin=off (-Dsanctuary.selfpin=false)");
            return;
        }
        Thread thread = new Thread(() -> {
            while (true) {
                try {
                    // 2026-11-27：10 秒一轮。原来 3 秒 + 包含 bootstrap 类，
                    // 在模型加载期与 defineHiddenClass 抢锁直接卡死（thread dump 已确认）。
                    // 现在探针只碰 mod 侧守卫类；间隔收回到 10 秒。
                    Thread.sleep(10_000L);
                } catch (InterruptedException ignored) {
                    // 中断状态已被清除，下一轮继续睡；绝不 return。
                }
                try {
                    SelfGuard.tick(inst);
                } catch (Throwable t) {
                    GuardRuntime.log("[SanctuaryAgent] selfpin tick failed: " + t);
                }
            }
        }, "SanctuaryAgent-SelfGuard");
        thread.setDaemon(true);
        thread.setContextClassLoader(SanctuaryAgent.class.getClassLoader());
        thread.start();

        // 2026-11-27：修复线程。只做"把被标脏的类还原"，一次一个、200ms 一次，
        // 不参与类定义路径，避免和 AV 的 nativeAddTrackedClass 抢类加载锁。
        Thread repair = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException ignored) {
                }
                try {
                    SelfGuard.repairTick(inst);
                } catch (Throwable ignored) {
                }
            }
        }, "SanctuaryAgent-SelfRepair");
        repair.setDaemon(true);
        repair.setContextClassLoader(SanctuaryAgent.class.getClassLoader());
        repair.start();

        GuardRuntime.log("[SanctuaryAgent] selfpin armed " + SelfGuard.statusLine());
    }

    /** 2026-11-18：不再按对手类名做 retransform watch；恢复 watch 只看本 agent 改过的类。 */
    private static final java.util.Set<String> WATCH = java.util.Set.of();

    private static volatile boolean watchArmed;

    /** mod 扫完 jar 推来新目标之后：把已加载的那些立刻 retransform 一遍。 */
    private static void armTargets() {
        Instrumentation inst = instrumentation;
        if (inst == null) {
            return;
        }
        try {
            java.util.List<Class<?>> batch = new java.util.ArrayList<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (GuardRuntime.isTarget(c.getName().replace('.', '/')) && inst.isModifiableClass(c)) {
                    batch.add(c);
                }
            }
            for (int i = 0; i < batch.size(); i += 40) {
                retransform(inst, batch.subList(i, Math.min(i + 40, batch.size()))
                        .toArray(new Class<?>[0]));
            }
            // 2026-11-18：不按对手恢复类点名；通用 restore watch 在 startRestoreKiller 里。
            GuardRuntime.log("[SanctuaryAgent] armTargets retransformed=" + batch.size()
                    + " totalTargets=" + GuardRuntime.targetCount());
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            GuardRuntime.log("[SanctuaryAgent] armTargets failed: " + t);
        }
    }

    /**
     * 拒绝恢复流程：用 AV 自己的 API 把恢复目标清空。
     *
     * <p>为什么不用 NEUTRALIZE：native 方法没有字节码，把 `nativeRetransformRestoreTargets`
     * 改成 `return` 是无效的；而 `registerClass` 的登记发生在我们的 attach 之前。
     * 正确的做法是调它自己的 `clear()` / `clearCache()`。</p>
     */
    /**
     * 2026-11-18：通用恢复 watch。
     *
     * <p>不再点名任何对手的“恢复类”，也不再调它的 clear/clearCache。
     * 只盯<b>本 agent 实际改过字节的类</b>：每 3 秒对这批类 retransform 一次，
     * 我们的 transformer 会重新应用字段/调用门。谁把字节恢复回去都走同一处理。</p>
     */
    /**
     * 通用恢复 watch —— 2026-11-21 改为「缓存 + 分级」。
     *
     * <p>原实现每 3 秒做一次：{@code getAllLoadedClasses()}（实测 5430 个类）→ 挑出改过的
     * ~312 个 → <b>逐个</b> {@code retransformClasses(c)}。也就是每轮 312 次单类重定义 +
     * 312 次我们的 ASM。实测在 JEI 注册期把单 tick 拖到 40 秒。</p>
     *
     * <p>现在按用户要求：</p>
     * <ul>
     *   <li><b>core</b>：傀儡本体的类（实体 / 索引 / 同步 / 宿主 golem 包），每 3 秒完整重打；</li>
     *   <li><b>writers</b>：其它被我们改过字节的写入方，每 10 轮（30 秒）批量重打一次；</li>
     *   <li>{@code Class[]} 缓存：只有 {@code MODIFIED_CLASSES} 增长或缓存超过 30 秒才重建，
     *       不再每轮遍历全部已加载类；</li>
     *   <li>重打一律 40 个一批。</li>
     * </ul>
     */
    private static void startRestoreKiller() {
        Thread thread = new Thread(() -> {
            boolean reported = false;
            int round = 0;
            while (true) {
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException e) {
                    return;
                }
                Instrumentation inst = instrumentation;
                if (inst == null) {
                    continue;
                }
                try {
                    round++;
                    WatchCache cache = watchCache(inst);
                    retransformBatched(inst, cache.core);
                    if (round % 10 == 0) {
                        retransformBatched(inst, cache.writers);
                    }
                    if (round % 20 == 0) {
                        // LivingEntity 这种巨型类：每 60 秒补一次就够，每 3 秒重算 frames 会明显卡。
                        retransformBatched(inst, cache.sealed);
                    }
                    if (!reported) {
                        GuardRuntime.log("[SanctuaryAgent] restore watch armed (core 3s / writers 30s / sealed 60s) core="
                                + cache.core.length + " writers=" + cache.writers.length
                                + " sealed=" + cache.sealed.length
                                + " modified=" + SanctuaryTransformer.modifiedClassCount());
                        reported = true;
                    }
                } catch (Throwable t) {
                    if (!reported) {
                        GuardRuntime.log("[SanctuaryAgent] restore watch failed: " + t);
                        reported = true;
                    }
                }
            }
        }, "SanctuaryRestoreWatch");
        thread.setDaemon(true);
        thread.start();
        GuardRuntime.log("[SanctuaryAgent] restore watch thread started (core 3s / writers 30s)");
    }

    // ------------------------------------------------------------------ 重打缓存（2026-11-21）

    private static final class WatchCache {
        final Class<?>[] core;
        final Class<?>[] writers;
        final Class<?>[] sealed;
        final int modified;
        final long builtAt;

        WatchCache(Class<?>[] core, Class<?>[] writers, Class<?>[] sealed, int modified, long builtAt) {
            this.core = core;
            this.writers = writers;
            this.sealed = sealed;
            this.modified = modified;
            this.builtAt = builtAt;
        }
    }

    private static volatile WatchCache watchCache;

    /** 傀儡本体相关：这些类的门消失 = 实体自己不再被保护，必须每轮重打。 */
    private static boolean isGolemCore(String internal) {
        if (SanctuaryTransformer.hasBodyReplace(internal)) {
            // LivingEntity 这类巨型类走 COMPUTE_FRAMES 重打一次很贵，单独放 sealed 组（60 秒一轮）。
            return false;
        }
        return internal.startsWith("net/minecraft/world/entity/")
                || internal.startsWith("net/minecraft/world/level/entity/")
                || internal.startsWith("net/minecraft/network/syncher/")
                || internal.startsWith("net/minecraft/util/ClassInstanceMultiMap")
                || internal.startsWith("dev/xkmc/modulargolems/")
                || internal.startsWith("dev/xkmc/l2")
                || internal.startsWith("a_silly_cat/golems_arsenal/");
    }

    /** 取（可能缓存的）重打目标；只有 modified 变化或缓存超 30 秒才扫全部已加载类。 */
    private static WatchCache watchCache(Instrumentation inst) {
        WatchCache cache = watchCache;
        long now = System.currentTimeMillis();
        int modified = SanctuaryTransformer.modifiedClassCount();
        if (cache != null && cache.modified == modified && now - cache.builtAt < 30_000L) {
            return cache;
        }
        java.util.Set<String> names = SanctuaryTransformer.modifiedClassNames();
        java.util.List<Class<?>> core = new java.util.ArrayList<>();
        java.util.List<Class<?>> writers = new java.util.ArrayList<>();
        java.util.List<Class<?>> sealed = new java.util.ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (!inst.isModifiableClass(c)) {
                continue;
            }
            String internal = c.getName().replace('.', '/');
            if (SanctuaryTransformer.hasBodyReplace(internal)) {
                sealed.add(c);
                continue;
            }
            if (!names.contains(internal)) {
                continue;
            }
            if (isGolemCore(internal)) {
                core.add(c);
            } else {
                writers.add(c);
            }
        }
        WatchCache built = new WatchCache(core.toArray(new Class<?>[0]),
                writers.toArray(new Class<?>[0]),
                sealed.toArray(new Class<?>[0]), modified, now);
        watchCache = built;
        GuardRuntime.log("[SanctuaryAgent] watch cache rebuilt core=" + built.core.length
                + " writers=" + built.writers.length
                + " sealed=" + built.sealed.length + " modified=" + modified);
        return built;
    }

    /** 批量重打：40 个一批，减少 JVM 侧 redefine 次数。 */
    private static void retransformBatched(Instrumentation inst, Class<?>[] classes) {
        if (classes == null || classes.length == 0) {
            return;
        }
        for (int i = 0; i < classes.length; i += 40) {
            int end = Math.min(i + 40, classes.length);
            Class<?>[] slice = java.util.Arrays.copyOfRange(classes, i, end);
            try {
                retransform(inst, slice);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 2026-11-22：对已加载的「方法体替换」目标类补一次 retransform。
     *
     * <p>这些是原版类（LivingEntity），既不在 TARGETS 里、也不一定在 attach 之后才加载，
     * 所以 defineClass 阶段的门可能整段错过。补这一次之后，restore watch 的 core 组
     * 每 3 秒会继续重打（LivingEntity 落在 {@code net/minecraft/world/entity/} 前缀下）。</p>
     */
    private static void retransformBodyReplace(Instrumentation inst) {
        try {
            java.util.List<Class<?>> batch = new java.util.ArrayList<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (SanctuaryTransformer.hasBodyReplace(c.getName().replace('.', '/'))
                        && inst.isModifiableClass(c)) {
                    batch.add(c);
                }
            }
            // 2026-12-01：DataItem 可能早于 agent 加载，补打一次，字段写门才会生效。
            // 不能用 Class.forName：agent 线程的 loader 看不到 MC（21:39 的 INIT-FAILED 就是它）。
            // 这里按名字字符串在已加载类里找，Class 对象自带正确的 loader。
            for (Class<?> loaded : inst.getAllLoadedClasses()) {
                if (loaded != null
                        && "net.minecraft.network.syncher.SynchedEntityData$DataItem".equals(loaded.getName())
                        && inst.isModifiableClass(loaded)) {
                    batch.add(loaded);
                    break;
                }
            }
            if (batch.isEmpty()) {
                GuardRuntime.log("[SanctuaryAgent] body-replace: no loaded target yet");
                return;
            }
            retransform(inst, batch.toArray(new Class<?>[0]));
            GuardRuntime.log("[SanctuaryAgent] body-replace retransformed=" + batch.size());
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] body-replace retransform failed: " + t);
        }
    }

    /** 只重转 SanctuaryTransformer 真正改过字节的类。 */
    private static void retransformModified(Instrumentation inst) {        java.util.Set<String> names = SanctuaryTransformer.modifiedClassNames();
        if (names.isEmpty()) {
            return;
        }
        java.util.List<Class<?>> batch = new java.util.ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (!inst.isModifiableClass(c)) {
                continue;
            }
            String internal = c.getName().replace('.', '/');
            if (names.contains(internal)) {
                batch.add(c);
            }
        }
        for (int i = 0; i < batch.size(); i += 40) {
            try {
                retransform(inst, batch.subList(i,
                        Math.min(i + 40, batch.size())).toArray(new Class<?>[0]));
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 按行为重打：不认对手名字，只认"我们的门类"。
     *
     * <p>小类 200ms 一轮、大类 1s 一轮 —— 目的是把"被恢复后的空窗"压到对手来不及杀人。
     * 这是对"换名字的恢复机制"的通用答案：我们不需要认识它，只需要比它快。</p>
     */
    private static void startFastRegate(Instrumentation inst) {
        Thread thread = new Thread(() -> {
            java.util.List<Class<?>> small = new java.util.ArrayList<>();
            java.util.List<Class<?>> big = new java.util.ArrayList<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String n = c.getName().replace('.', '/');
                if (!inst.isModifiableClass(c)) {
                    continue;
                }
                if ("net/minecraft/util/ClassInstanceMultiMap".equals(n)
                        || "net/minecraft/world/level/entity/EntitySection".equals(n)) {
                    small.add(c);
                } else if ("net/minecraft/world/entity/Entity".equals(n)
                        || "net/minecraft/world/entity/LivingEntity".equals(n)) {
                    big.add(c);
                }
            }
            try { Thread.sleep(90000L); } catch (InterruptedException e) { return; }
            GuardRuntime.log("[SanctuaryAgent] fast regate armed small=" + small.size() + " big=" + big.size());
            long tick = 0;
            while (true) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    return;
                }
                tick++;
                try {
                    if (!small.isEmpty()) {
                        retransform(inst, small.toArray(new Class<?>[0]));
                    }
                    if (tick % 10 == 0 && !big.isEmpty()) {
                        retransform(inst, big.toArray(new Class<?>[0]));
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "SanctuaryFastRegate");
        thread.setDaemon(true);
        thread.start();
    }

    /** 原版关卡类单独一条慢线程：它们太大，1 秒重打会卡。 */
    private static void startVanillaRegate(Instrumentation inst) {
        if (!SanctuaryTransformer.hasVanillaGates()) {
            // VANILLA_GATES 为空时这条线程只是每 20 秒遍历一遍全部已加载类，纯浪费。
            GuardRuntime.log("[SanctuaryAgent] vanilla regate skipped (no vanilla gates)");
            return;
        }
        try {
            Thread thread = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(20000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        for (Class<?> c : inst.getAllLoadedClasses()) {
                            String n = c.getName().replace('.', '/');
                            if (SanctuaryTransformer.isVanillaGateClass(n) && inst.isModifiableClass(c)) {
                                retransform(inst, c);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "SanctuaryVanillaRegate");
            thread.setDaemon(true);
            thread.start();
            GuardRuntime.log("[SanctuaryAgent] vanilla regate armed (20s)");
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            GuardRuntime.log("[SanctuaryAgent] vanilla regate failed: " + t);
        }
    }

    /** 由 mod 层在服务端启动完成后调用（反射入口），避免加载期重定义。 */
    /** 2026-12-01：按名字在已加载类里找 DataItem，再用统一入口（trust 作用域）补打。 */
    private static void retransformDataItem(Instrumentation inst) {
        try {
            for (Class<?> loaded : inst.getAllLoadedClasses()) {
                if (loaded != null
                        && "net.minecraft.network.syncher.SynchedEntityData$DataItem".equals(loaded.getName())
                        && inst.isModifiableClass(loaded)) {
                    retransform(inst, loaded);
                    GuardRuntime.log("[SanctuaryAgent] DATAITEM-GATE world-ready retransform");
                    return;
                }
            }
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] DATAITEM-GATE world-ready retransform failed: " + t);
        }
    }

    public static void armWatch() {
        if (watchArmed) {
            return;
        }
        watchArmed = true;
        // 2026-11-22：宿主类权威层是否真的落地，必须显式报告。
        // 之前它静默失效过一次（GuardedEntity 在 attach 前已加载，没人补 retransform）。
        try {
            if (!SanctuaryTransformer.modifiedClassNames().contains(SanctuaryTransformer.GUARDED_ENTITY)) {
                GuardRuntime.log("[SanctuaryAgent] WARN guarded-entity layer INACTIVE (host class not patched);"
                        + " golem health authority falls back to LivingEntity only");
            } else {
                GuardRuntime.log("[SanctuaryAgent] guarded-entity layer active");
            }
        } catch (Throwable ignored) {
        }
        Instrumentation inst = instrumentation;
        if (inst != null) {
            // 2026-12-01：世界就绪后再补打一次 DataItem。
            // 这时 Mixin 与其它 mod 的 transformer 都已注册完，逆序调用下我们最后执行。
            // C1 只拒我们自己包里的类，原版 DataItem 不在拒绝范围，这次 retransform 不会被自己挡。
            retransformDataItem(inst);
            // startRetransformWatch(inst);  // 打架：它 150ms 就 burst，我们追不上，先关
            // startFastRegate(inst);       // 打架：同上
            // startVanillaRegate(inst);    // 打架：同上
            // startFastRegate(inst);       // 打架：同上
            // 2026-11-18：不再周期 retransform 所有 modified 类。
            // 这会在服务器线程加载 chunk 时抢类锁，造成 join world 卡死。
            // SanctuaryTransformer 本身会在“别人 retransform/恢复”时被调用并重新打补丁；
            // 恢复对抗不再靠我们主动周期性重打。
        } else {
            GuardRuntime.log("[SanctuaryAgent] armWatch without instrumentation");
        }
    }

    private static void startRetransformWatch(Instrumentation inst) {
        try {
            java.util.List<Class<?>> watched = new java.util.ArrayList<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (WATCH.contains(c.getName()) && inst.isModifiableClass(c)) {
                    watched.add(c);
                }
            }
            GuardRuntime.log("[SanctuaryAgent] retransform watch armed classes=" + watched.size());
            if (watched.isEmpty()) {
                return;
            }
            Thread thread = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        retransform(inst, watched.toArray(new Class<?>[0]));
                    } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
                        GuardRuntime.log("[SanctuaryAgent] retransform watch failed: " + t);
                    }
                }
            }, "SanctuaryRetransformWatch");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            GuardRuntime.log("[SanctuaryAgent] retransform watch arming failed: " + t);
        }
    }


    private static void retransformHostile(Instrumentation inst) {
        try {
            java.util.List<Class<?>> batch = new java.util.ArrayList<>();
            SanctuaryTransformer current = transformer;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String name = c.getName().replace('.', '/');
                if (SanctuaryTransformer.isHostile(name) && inst.isModifiableClass(c)) {
                    // 先用原始 class bytes 做常量池预筛；不命中就不 retransform。
                    byte[] bytes = readClassBytes(c);
                    if (current != null && !current.isInterested(name, bytes)) {
                        continue;
                    }
                    batch.add(c);
                }
            }
            for (int i = 0; i < batch.size(); i += 40) {
                retransform(inst, batch.subList(i, Math.min(i + 40, batch.size()))
                        .toArray(new Class<?>[0]));
            }
            GuardRuntime.log("[SanctuaryAgent] retransformed hostile classes=" + batch.size()
                    + " modified=" + SanctuaryTransformer.modifiedClassCount());
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            GuardRuntime.log("[SanctuaryAgent] retransform failed: " + t);
        }
    }

    private static byte[] readClassBytes(Class<?> cls) {
        try (java.io.InputStream in = cls.getClassLoader()
                .getResourceAsStream(cls.getName().replace('.', '/') + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * P1：把类字节过一遍我们的 transformer，生成"空方法体"版本（供 JVMTI redefine 用）。
     *
     * <p>必须用同一个 transformer 实例：quarantine 分支在 {@code visitMethod} 最前面，
     * 只有它知道哪些方法被打了标签。</p>
     */
    private static byte[] neuterBytes(Class<?> type) {
        SanctuaryTransformer t = transformer;
        if (type == null || t == null) {
            return null;
        }
        try {
            byte[] bytes = readClassBytes(type);
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            return t.transform(type.getClassLoader(), type.getName().replace('.', '/'), type,
                    type.getProtectionDomain(), bytes);
        } catch (Throwable th) {
            return null;
        }
    }

    /** P1：反射调用 mod 侧的 NativeProbe.redefine（它持有 DLL 与 JVMTI 环境）。 */
    private static int nativeRedefine(String dotted, byte[] bytes) {
        try {
            ClassLoader loader = GuardRuntime.modLoader();
            if (loader == null) {
                loader = Thread.currentThread().getContextClassLoader();
            }
            Class<?> probe = Class.forName(
                    "a_silly_cat.golems_arsenal.guard.sanctuary.NativeProbe", false, loader);
            Object rc = probe.getMethod("redefine", String.class, byte[].class)
                    .invoke(null, dotted, bytes);
            return rc instanceof Number number ? number.intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    public static Instrumentation instrumentation() {
        return instrumentation;
    }

    /**
     * 把 GuardRuntime 单独塞进 bootstrap classpath。
     *
     * <p>补丁代码运行在 modlauncher 的 TransformingClassLoader 里，它看不到系统类加载器，
     * 直接引用 agent 里的 GuardRuntime 会 NoClassDefFoundError（2026-11-07 20:45 的服务端崩溃）。
     * bootstrap 是唯一所有加载器都可见的层；但整个 agent 含 shade 过的 ASM，塞进 bootstrap
     * 会和 Forge/ModLauncher 的 ASM 冲突，所以只放一个只含 GuardRuntime 的小 stub。</p>
     */
    /**
     * 所有 retransform 的统一入口（2026-11-23）。
     *
     * <p>每次调用前先把我们的 transformer 钉回链头：HotSpot 的 TransformerManager 按
     * mTransformerList <b>逆序</b>调用，index 0 的最后执行、最后返回，它的字节才是最终结果。
     * 我们是运行时 attach，天然被追加到末尾、最先执行，于是会被后注册的一方覆盖。</p>
     *
     * <p>钉在头部只认"哪个元素包着我们自己那个 transformer 引用"，不含任何对方的标识。</p>
     */
    private static void retransform(Instrumentation inst, Class<?>... classes) {
        TransformerPriority.pinToHead();
        try {
        GuardRuntime.trustEnter();
        try {
            inst.retransformClasses(classes);
        } finally {
            GuardRuntime.trustExit();
        }
        } catch (java.lang.instrument.UnmodifiableClassException e) {
            GuardRuntime.log("[SanctuaryAgent] retransform rejected (unmodifiable): " + e.getMessage());
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] retransform failed: " + t);
        }
    }

    /**
     * 2026-12-01：bootstrap stub 完整性自检。
     *
     * <p>bootstrap 层只放 GuardRuntime + Quarantine；它们的<b>嵌套类</b>必须一起进 stub，
     * 否则运行期会出现 {@code NoClassDefFoundError: GuardRuntime$UuidVault} —— 表现是
     * armWatch/protect 全部半失效，但日志里看起来"已经装上了"。</p>
     */
    /**
     * 2026-12-01：卡死取证线程。
     *
     * <p>mod 每 tick 调 {@code GuardRuntime.noteServerTick()}；这里超过 10 秒没心跳就把
     * 所有线程栈写进 agent 日志（关键行立即 flush）。21:19 那一局卡死时没有任何栈可看，
     * 这个线程就是为下一次准备的。</p>
     */
    private static void startStallWatch() {
        Thread thread = new Thread(() -> {
            long lastDump = 0L;
            while (true) {
                try {
                    Thread.sleep(5000L);
                    long last = GuardRuntime.lastServerTick();
                    if (last <= 0L) {
                        continue;
                    }
                    long now = System.currentTimeMillis();
                    long age = now - last;
                    if (age > 10_000L && now - lastDump > 30_000L) {
                        lastDump = now;
                        GuardRuntime.dumpAllThreads("server tick stalled " + age + "ms");
                    }
                } catch (InterruptedException ie) {
                    return;
                } catch (Throwable ignored) {
                }
            }
        }, "SanctuaryAgent-StallWatch");
        thread.setDaemon(true);
        thread.start();
        GuardRuntime.log("[SanctuaryAgent] stall watch armed (10s)");
    }

    private static boolean stubComplete() {
        try {
            ClassLoader loader = GuardRuntime.class.getClassLoader();
            Class.forName("sanctuary.agent.GuardRuntime$UuidVault", false, loader);
            GuardRuntime.log("[SanctuaryAgent] bootstrap stub ok (nested classes visible)");
            return true;
        } catch (Throwable t) {
            System.err.println("[SanctuaryAgent] STUB-INCOMPLETE: " + t);
            return false;
        }
    }

    private static void appendBootstrapStub(Instrumentation inst) {
        try (java.io.InputStream in = SanctuaryAgent.class.getResourceAsStream("/sanctuary-bootstrap.jar")) {
            if (in == null) {
                System.err.println("[SanctuaryAgent] bootstrap stub missing");
                return;
            }
            java.nio.file.Path stub = java.nio.file.Files.createTempFile("sanctuary-bootstrap-", ".jar");
            java.nio.file.Files.copy(in, stub, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            stub.toFile().deleteOnExit();
            inst.appendToBootstrapClassLoaderSearch(new java.util.jar.JarFile(stub.toFile()));
            System.err.println("[SanctuaryAgent] bootstrap stub appended: " + stub);
        } catch (Throwable t) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                java.nio.file.Files.writeString(java.nio.file.Path.of("sanctuary-agent-fail.txt"), java.time.LocalDateTime.now() + "\n" + sw);
            } catch (Throwable ignored) { }
            System.err.println("[SanctuaryAgent] bootstrap stub failed: " + t);
        }
    }
}