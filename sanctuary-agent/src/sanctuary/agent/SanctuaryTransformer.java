package sanctuary.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 引擎层的两道门：
 *
 * <ol>
 *   <li><b>方法入口</b>：把"硬清除/处决"入口的第一行改成一进方法就 {@code GuardRuntime.block(...)}；</li>
 *   <li><b>字段写入</b>：把外来模组对 {@code DataItem.f_135391_}（血量槽）、
 *       {@code Entity.f_19825_/f_19826_/f_185933_}（坐标）、{@code f_146795_}（removalReason）、
 *       {@code isAddedToWorld}/{@code canUpdate} 的 {@code PUTFIELD} 换成 {@code GuardRuntime.putX(...)}。</li>
 * </ol>
 *
 * <p>字段替换是"栈中立"的：PUTFIELD 时栈上正好是 {@code [obj, value]}，我们压一个 site 常量再
 * 调静态方法（消费三个槽），不需要 {@code DUP}/{@code SWAP} 那套栈操作，也不会改变 max stack。
 * 因此字段门这条路径用 {@code ClassWriter(reader, 0)}（不重算帧）——只有方法入口那条需要算帧。</p>
 *
 * <p>只改 {@link #HOSTILE} 里列出的写入方；原版 / 宿主 / 我们自己的写一律不碰。</p>
 */
public final class SanctuaryTransformer implements ClassFileTransformer {

    private static final String RUNTIME = "sanctuary/agent/GuardRuntime";

    /** 会被字段门处理的写入方。白名单之外的类不生成字段门。 */
    /**
     * 2026-11-18：不再维护对手包前缀。保留空数组只为兼容旧调用点；
     * 真正的覆盖是 transform() 里的 isModClass(domain) 分支（所有 mods 类）。
     */
    private static final String[] HOSTILE = {};

    /**
     * 已知良好 mod 的 jar 关键字（2026-11-30）：这些 jar 里的类**一个字节都不改**。
     * 判据是 jar 位置（code source），不是包名——包名可以伪造，jar 名不能。
     */
    private static final String[] SKIP_JARS = {
            "yes_steve_model", "yesstevemodel", "/ysm", "ysm-",
            "modulargolems", "l2library", "l2itemselector", "l2serial", "mob_weapon_api",
            "jei-", "jade-", "jeiintegration", "curios", "embeddium", "oculus"
    };

    /** key = owner.name，value = GuardRuntime 里对应的方法名。 */
    private static final Map<String, String> FIELD_RULES = new HashMap<>();

    /**
     * 允许挂"字段写门"的**原版类**（2026-12-01）。
     *
     * <p>只放真正需要的类：{@code DataItem} 的血格值。加别的类之前先确认
     * 它的字段写不会被原版自己频繁触发（否则会误伤正常逻辑）。</p>
     */
    private static final java.util.Set<String> VANILLA_FIELD_CLASSES = java.util.Set.of();
    // 2026-12-01 去重：DataItem.f_135391_ 不再走这里 —— 由 DataItemFieldGate 统一接管
    // （策略是"只拦下降"，允许治疗；两者同时存在会变成两套策略互相覆盖）。

    static {
        // 血量所在槽
        FIELD_RULES.put("net/minecraft/network/syncher/SynchedEntityData$DataItem.f_135391_", "putObject");
        // 坐标：1.20.1 的 position 是 Vec3 f_19825_，不是 x/y/z 三个 double
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19825_", "putObject");
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19826_", "putObject");
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_185933_", "putObject");
        // 移除 / 冻结
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_146795_", "putObject");
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_146801_", "putObject");
        FIELD_RULES.put("net/minecraft/world/entity/Entity.isAddedToWorld", "putBoolean");
        FIELD_RULES.put("net/minecraft/world/entity/Entity.canUpdate", "putBoolean");
        // 2026-11-22：super-steve 的 killEntity 不只用上面四个字段，它会把实体"拆成不能看的样子"。
        // 这些字段都没有 setter，正常 mod 不会去写；写它们只可能是在伪造"已死/已移除"。
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19828_", "putObject");    // bb（碰撞箱→0 体积）
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19823_", "putObject");    // passengers
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19794_", "putBoolean");   // noPhysics
        FIELD_RULES.put("net/minecraft/world/entity/Entity.f_19840_", "putBoolean");
        FIELD_RULES.put("net/minecraft/world/entity/LivingEntity.f_20919_", "putInt");     // deathTime
        FIELD_RULES.put("net/minecraft/world/entity/LivingEntity.f_20890_", "putBoolean"); // dead
        FIELD_RULES.put("net/minecraft/world/entity/LivingEntity.f_20945_", "putObject");  // effects
        // 注意：1.20.1 的 LivingEntity 没有独立 health 字段 —— getHealth 直接读
        // SynchedEntityData 的 DATA_HEALTH_ID（f_20961_），底层写已经被 DataItem 字段门覆盖。
        // 血量权威改由下面的 BODY_REPLACE 整方法体替换承担。
    }

    /**
     * 整方法体替换：{@code key = owner#name+desc}（SRG 名，运行时类就是 SRG）。
     *
     * <p>为什么不是 @Inject / 不是 headPatch：对手（toaru）在 {@code getHealth} 上用
     * {@code priority = Integer.MAX_VALUE} 注入。Mixin 的注入只改方法体的一部分，而我们在
     * retransform 阶段把<b>整个方法体</b>换掉 —— 谁最后写谁赢，agent transformer 在链尾。</p>
     *
     * <p>替换后的方法体没有跳转、没有 try-catch，所以只需要 COMPUTE_MAXS。</p>
     */
    private static final Map<String, String> BODY_REPLACE = new HashMap<>();

    static {
        String living = "net/minecraft/world/entity/LivingEntity";
        BODY_REPLACE.put(living + "#m_21223_()F", "health");      // getHealth
        BODY_REPLACE.put(living + "#m_6084_()Z", "alive");        // isAlive
        BODY_REPLACE.put(living + "#m_21224_()Z", "dead");        // isDeadOrDying
        BODY_REPLACE.put(living + "#m_21153_(F)V", "sethealth");  // setHealth
    }

    public static boolean hasBodyReplace(String className) {
        if (className == null) {
            return false;
        }
        String prefix = className + "#";
        for (String key : BODY_REPLACE.keySet()) {
            if (key.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 宿主类权威层（2026-11-22）
    //
    // 为什么不在 LivingEntity 上做：toaru 的 mixin 注入的是**父类** LivingEntity 的方法体，
    // 而傀儡的真实类型是 dev.xkmc.modulargolems.content.entity.common.GuardedEntity，
    // 它自己覆写了 getHealth / setHealth（setHealth 是 final）。虚分派走子类 →
    // 父类里被 toaru 注入的代码**根本不会执行**。
    //
    // 所以最稳的位置是宿主类本身：
    //   getHealth   → 读密封值（不碰 DataItem）
    //   setHealth   → 只接受宿主链写入
    //   isAlive / isDeadOrDying → 补两个覆写（GuardedEntity 原本没有，走的是 LivingEntity 的）
    //
    // 全部替换成「一次静态调用 + 返回」，没有跳转，所以 COMPUTE_MAXS 就够。

    static final String GUARDED_ENTITY = "dev/xkmc/modulargolems/content/entity/common/GuardedEntity";

    /** 已存在的方法 → 直接替换方法体。 */
    private static final Map<String, String> GUARDED_REPLACE = new HashMap<>();

    /** 不存在的方法 → 生成覆写（虚分派到我们）。 */
    private static final Map<String, String> GUARDED_ADD = new HashMap<>();

    static {
        GUARDED_REPLACE.put("m_21223_()F", "health");
        GUARDED_REPLACE.put("m_21153_(F)V", "sethealth");
        GUARDED_ADD.put("m_6084_()Z", "alive");
        GUARDED_ADD.put("m_21224_()Z", "dead");
    }

    public static boolean isGuardedEntity(String className) {
        return GUARDED_ENTITY.equals(className);
    }


    /** 生成「一次静态调用 + 返回」的方法体。 */
    private static MethodVisitor emitSimpleCall(MethodVisitor mv, String kind) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        switch (kind) {
            case "health" -> {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "healthOrRaw",
                        "(Ljava/lang/Object;)F", false);
                mv.visitInsn(Opcodes.FRETURN);
            }
            case "alive" -> {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "aliveOrRaw",
                        "(Ljava/lang/Object;)Z", false);
                mv.visitInsn(Opcodes.IRETURN);
            }
            case "dead" -> {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "deadOrDyingOrRaw",
                        "(Ljava/lang/Object;)Z", false);
                mv.visitInsn(Opcodes.IRETURN);
            }
            case "sethealth" -> {
                mv.visitVarInsn(Opcodes.FLOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "setHealthGuarded",
                        "(Ljava/lang/Object;F)V", false);
                mv.visitInsn(Opcodes.RETURN);
            }
            default -> mv.visitInsn(Opcodes.RETURN);
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        return mv;
    }

    /** 整段替换已有方法体（丢弃原逻辑，含别人 mixin 注入的）。 */
    private static MethodVisitor replaceBody(MethodVisitor mv, String kind) {
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                super.visitVarInsn(Opcodes.ALOAD, 0);
                switch (kind) {
                    case "health" -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "healthOrRaw",
                                "(Ljava/lang/Object;)F", false);
                        super.visitInsn(Opcodes.FRETURN);
                    }
                    case "sethealth" -> {
                        super.visitVarInsn(Opcodes.FLOAD, 1);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "setHealthGuarded",
                                "(Ljava/lang/Object;F)V", false);
                        super.visitInsn(Opcodes.RETURN);
                    }
                    default -> super.visitInsn(Opcodes.RETURN);
                }
            }

            @Override public void visitInsn(int opcode) { }
            @Override public void visitIntInsn(int opcode, int operand) { }
            @Override public void visitVarInsn(int opcode, int varIndex) { }
            @Override public void visitTypeInsn(int opcode, String type) { }
            @Override public void visitFieldInsn(int opcode, String owner, String name, String descriptor) { }
            @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf) { }
            @Override public void visitInvokeDynamicInsn(String name, String descriptor, org.objectweb.asm.Handle bsm, Object... bsmArgs) { }
            @Override public void visitJumpInsn(int opcode, Label label) { }
            @Override public void visitLabel(Label label) { }
            @Override public void visitLdcInsn(Object value) { }
            @Override public void visitIincInsn(int varIndex, int increment) { }
            @Override public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) { }
            @Override public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) { }
            @Override public void visitTryCatchBlock(Label start, Label end, Label handler, String type) { }
            @Override public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) { }
            @Override public void visitLocalVariable(String name, String descriptor, String signature, Label start, Label end, int index) { }
            @Override public void visitLineNumber(int line, Label start) { }
        };
    }

    /** 2026-11-18：不再按对手类名打 trace；保留空集合兼容旧路径。 */
    private static final java.util.Set<String> TRACE = java.util.Collections.emptySet();

    /**
     * 直接"废掉"的方法（整类）。
     *
     * <p>2026-11-10 实测：AV 的 `ClassRestoreManager` 把原版字节缓存在 **native** 里
     * （`NativeAgentBridge.nativeRegisterRestoreClass` / `nativeRetransformRestoreTargets`），
     * 每 ~0.4 秒把我们的目标类恢复一次（2 分钟里 VanShRadiantSun 被恢复 367 次）。
     * 在 Java 层重打永远追不上，所以直接把它的"注册/重放"入口做成空方法。</p>
     */
    /**
     * 2026-11-18：不再按对手恢复类整类 neutralize。
     * 恢复对抗改为 SanctuaryRestoreWatch：只对“本 agent 改过的类”做 retransform watch。
     */
    private static final Map<String, String[]> NEUTRALIZE = new HashMap<>();

    

    public static java.util.Set<String> neutralizeNames() {
        return NEUTRALIZE.keySet();
    }

    private static boolean matchesAny(String name, String[] prefixes) {
        for (String prefix : prefixes) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 2026-11-28锛欽DK 鍙嶅皠闂ㄣ€?     *
     * <p>{@code Method#invoke(Object,Object[])} 涓?{@code Field#set*(Object,...)} 鐨勫ご閮?     * 鎻掍竴鏉?{@code GuardRuntime} 妫€鏌ワ紙鍛戒腑鍙椾繚鎶ゅ疄浣?+ 鍗遍櫓鏂规硶/瀛楁鎵?     * {@code IllegalAccessException}锛夈€傚彧鍔?杩欎袱涓叆鍙ｏ紝涓嶅姩鍏跺畠鍙嶅皠銆?/p>
     */
    private static byte[] injectJdkReflectGuard(String className, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc,
                                             String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                if (mv == null) {
                    return null;
                }
                boolean methodInvoke = "java/lang/reflect/Method".equals(className)
                        && "invoke".equals(name)
                        && "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;".equals(desc);
                boolean fieldSet = "java/lang/reflect/Field".equals(className)
                        && name.startsWith("set")
                        && desc.startsWith("(Ljava/lang/Object;");
                if (!methodInvoke && !fieldSet) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        if (methodInvoke) {
                            super.visitVarInsn(Opcodes.ALOAD, 2);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                    "sanctuary/agent/GuardRuntime", "reflectInvokeCheck",
                                    "(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)V", false);
                        } else {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                    "sanctuary/agent/GuardRuntime", "checkFieldWrite",
                                    "(Ljava/lang/reflect/Field;Ljava/lang/Object;)V", false);
                        }
                    }
                };
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    /** 方法一进就按返回类型立刻返回（void → return，int → 0，引用 → null）。 */
    private static MethodVisitor alwaysReturn(MethodVisitor mv, String desc) {        Type ret = Type.getReturnType(desc);
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                emitDefaultReturn(mv, ret);
            }
        };
    }

    /**
     * 空方法体：丢掉原方法的全部指令，只留一个按返回类型生成的默认返回。
     *
     * <p>和 {@link #alwaysReturn} 的区别：那个是在原方法体前面插一句 return，原指令还在（死代码）；
     * 这个是把原指令<b>全部丢掉</b>。用于"行为标签"命中的方法 —— 目标不是让它提前返回，
     * 而是让它<b>再也无法执行任何写操作</b>。</p>
     */
    private static MethodVisitor neutered(MethodVisitor mv, String desc) {
        Type ret = Type.getReturnType(desc);
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                emitDefaultReturn(mv, ret);
            }

            @Override public void visitInsn(int opcode) { }
            @Override public void visitIntInsn(int opcode, int operand) { }
            @Override public void visitVarInsn(int opcode, int varIndex) { }
            @Override public void visitTypeInsn(int opcode, String type) { }
            @Override public void visitFieldInsn(int opcode, String owner, String name, String descriptor) { }
            @Override public void visitMethodInsn(int opcode, String owner, String name,
                                                  String descriptor, boolean itf) { }
            @Override public void visitInvokeDynamicInsn(String name, String descriptor,
                                                         org.objectweb.asm.Handle bsm, Object... bsmArgs) { }
            @Override public void visitJumpInsn(int opcode, Label label) { }
            @Override public void visitLabel(Label label) { }
            @Override public void visitLdcInsn(Object value) { }
            @Override public void visitIincInsn(int varIndex, int increment) { }
            @Override public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) { }
            @Override public void visitLookupSwitchInsn(Label dflt, int[] keys, Label... labels) { }
            @Override public void visitTryCatchBlock(Label start, Label end, Label handler, String type) { }
            @Override public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) { }
            @Override public void visitLocalVariable(String name, String descriptor, String signature,
                                                     Label start, Label end, int index) { }
            @Override public void visitLineNumber(int line, Label start) { }
        };
    }

    private final Map<String, Rule> rules = new HashMap<>();
    private final boolean patchObjectReturns;
    /** 字段门是否已经成功套过一次（用于区分"首次应用"与"被别人覆盖后重套"）。 */
    private static volatile boolean gateAppliedOnce;
    /** 真正改过字节的类（internal name）；后续重转只碰这批。 */
    private static final Set<String> MODIFIED_CLASSES = ConcurrentHashMap.newKeySet();
    /** 已经打过 patch 日志的类（重打时不重复刷屏）。 */
    private static final Set<String> PATCH_LOGGED = ConcurrentHashMap.newKeySet();
    private static final Map<String, Integer> PATCH_COUNTS = new ConcurrentHashMap<>();
    /** 已确认 no-op 的类 + 字节哈希，避免重复 ASM。 */
    private final Map<String, Integer> noPatchHash = new ConcurrentHashMap<>();

    /** 预筛常量池里是否出现字段/方法门需要的东西；不命中就不进 ASM。 */
    /*
     * 2026-11-24：needle 必须"高特异"，否则等于让每个 mod 类都进 ASM。
     *
     * 事故：原来的列表里有 "remove"/"kill"/"die"/"getHealth"/"java/util/Iterator"
     * 这类词，几乎每个 mod 类都会命中（JEI 的 EditModeConfig 含 remove、
     * 绝大多数类引用 Iterator）。结果是进入世界时 JEI 注册配方要跑几千个类的
     * COMPUTE_FRAMES，单 tick 40963ms，游戏卡死闪退。
     *
     * 现在的原则：
     *   1) 只留 SRG 字段名/方法名和 JDK 内部类型名 —— 这些字符串不会偶然出现；
     *   2) 模糊词全部删除，改为依赖 GuardRuntime.TARGETS（扫 jar 常量池得出的
     *      危险类，本身已经是技术条件筛选的结果）；
     *   3) 新增条目必须能回答"普通 mod 类会不会含这个字符串"。
     */
    private static final String[] INTEREST_NEEDLES = {
            "f_135391_",            // SynchedEntityData.DataItem.value
            "f_19825_", "f_19826_", // position / blockPosition
            "f_185933_",            // DeltaMovement
            "f_146795_",            // removalReason
            "f_146801_",            // isAddedToWorld
            "f_146810_", "f_146808_", "f_146809_",
            "f_19828_",             // boundingBox
            "f_20890_", "f_20919_", // dead / deathTime
            "m_146870_",            // discard()
            "m_142036_",            // setRemoved(reason)
            "sun/misc/Unsafe",
            "jdk/internal/misc/Unsafe",
            "java/lang/instrument/Instrumentation",
            "setFieldModificationWatch"
    };
    /** 类层次缓存，避免每条帧都 Class.forName。 */
    private static final Map<String, Class<?>> CLASS_RESOLVE_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> COMMON_SUPER_CACHE = new ConcurrentHashMap<>();

    public SanctuaryTransformer(boolean patchObjectReturns) {
        this.patchObjectReturns = patchObjectReturns;
        // 2026-11-18 去针对化：不再按对手类名注册方法入口。
        // 防御只看“所有 mods 类的字段写/方法调用”这一技术条件；
        // rules 保留为空容器只为兼容旧代码路径，transform 的 isModClass 分支才是覆盖来源。
    }

    /** 这个类是不是要过字段门。 */
    private static boolean isModClass(java.security.ProtectionDomain domain) {
        try {
            if (domain == null || domain.getCodeSource() == null || domain.getCodeSource().getLocation() == null) {
                return false;
            }
            String location = domain.getCodeSource().getLocation().toString().replace('\\', '/').toLowerCase();
            // 2026-11-30: 知名 mod 白名单 —— 这些 jar 的类一律不改字节。
            // ysm（Yes Steve Model）每次加载模型都要走 JNI/反射，被我们的门扫到就会反复重载。
            for (String skip : SKIP_JARS) {
                if (location.contains(skip)) {
                    return false;   // 2026-11-30: 已知良好 mod 的联动/显示层一律不改字节
                }
            }
            return location.contains("/mods/") || location.endsWith("/mods");
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isHostile(String className) {
        if (className == null) {
            return false;
        }
        // 数据驱动优先：mod 扫 jar 推过来的类。
        if (GuardRuntime.isTarget(className)) {
            return true;
        }
        for (String prefix : HOSTILE) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** Heartbeat 用：当前规则命中的类（点分名）。 */
    public Set<String> patchedClassNames() {
        Set<String> out = new java.util.HashSet<>();
        for (String key : rules.keySet()) {
            out.add(key.replace('/', '.'));
        }
        return out;
    }

    /** 真正被改过字节的类（internal name），供后续只重转这批。 */
    public static Set<String> modifiedClassNames() {
        return new java.util.HashSet<>(MODIFIED_CLASSES);
    }

    public static int modifiedClassCount() {
        return MODIFIED_CLASSES.size();
    }

    /** 给已加载类补 retransform 前的轻量判断；bytes 为 null 时保守放行。 */
    public boolean isInterested(String className, byte[] bytes) {
        if (rules.containsKey(className)
                || NEUTRALIZE.containsKey(className)
                || isVanillaGateClass(className)
                || TRACE.contains(className)) {
            return true;
        }
        return bytes == null || containsInterestNeedle(bytes);
    }

    /**
     * 常量池里的字符串是 modified UTF-8（对这些 needle 来说就是 ASCII）。
     *
     * <p>2026-11-24：原来是 {@code new String(bytes, ISO_8859_1).contains(...)} ——
     * 每个 mod 类都要分配一个和 class 文件一样大的 String，几千个类下来是几百 MB 的
     * 垃圾，直接压垮 GC。现在改成在 {@code byte[]} 上直接搜，零分配。</p>
     */
    private static boolean containsInterestNeedle(byte[] bytes) {
        if (bytes == null || bytes.length < 8) {
            return false;
        }
        for (String needle : INTEREST_NEEDLES) {
            if (indexOfLatin1(bytes, needle)) {
                return true;
            }
        }
        return false;
    }

    /** 在字节数组里找 ASCII 子串；找到返回 true。零分配。 */
    private static boolean indexOfLatin1(byte[] hay, String needle) {
        int n = needle.length();
        int max = hay.length - n;
        if (n == 0 || max < 0) {
            return false;
        }
        byte first = (byte) needle.charAt(0);
        outer:
        for (int i = 0; i <= max; i++) {
            if (hay[i] != first) {
                continue;
            }
            for (int j = 1; j < n; j++) {
                if (hay[i + j] != (byte) needle.charAt(j)) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    public Map<String, Rule> rules() {
        return rules;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain domain, byte[] classfileBuffer) {
        if (className == null) {
            return null;
        }
        // 0) 自保：我们自己的类被外部 retransform 时，把钉住的原始字节还回去。
        //    这一条先于所有业务门执行，且不依赖任何判定表（表被清了也照样生效）。
        byte[] pinned = SelfGuard.intercept(className, classBeingRedefined, classfileBuffer);
        if (pinned != null) {
            return pinned;
        }
        // 2026-12-01：字段级直写门。只改一个类、一条 PUTFIELD，不引入分支/不改 frames。
        if (DataItemFieldGate.TARGET.equals(className)) {
            try {
                // retransform 时 classBeingRedefined 就是正确的 Class（在 MC 的 loader 里），
                // 用它解析 f_135391_ 的偏移；首次加载时它可能为 null，等补打那一轮再设。
                if (classBeingRedefined != null && GuardRuntime.dataItemOffset() < 0) {
                    try {
                        java.lang.reflect.Field valueField =
                                classBeingRedefined.getDeclaredField("f_135391_");
                        valueField.setAccessible(true);
                        GuardRuntime.setDataItemField(valueField);
                    } catch (Throwable t) {
                        GuardRuntime.log("[SanctuaryAgent] DATAITEM-FIELD-LOOKUP-FAILED " + t);
                    }
                }
                boolean inputHasGate = DataItemFieldGate.containsGate(classfileBuffer);
                byte[] gated = DataItemFieldGate.apply(classfileBuffer);
                if (gated != classfileBuffer) {
                    if (gateAppliedOnce && !inputHasGate) {
                        // 之前套过、这次送来的字节里却没有我们的调用 = 上一位把我们覆盖了。
                        // apply() 已经重新套上（幂等），这里记账。
                        GuardRuntime.noteGate("REAPPLIED");
                        GuardRuntime.log("[SanctuaryAgent] DATAITEM-GATE-REAPPLIED (was overwritten)");
                    } else {
                        GuardRuntime.noteGate("APPLIED");
                        GuardRuntime.log("[SanctuaryAgent] DATAITEM-GATE applied");
                    }
                    gateAppliedOnce = true;
                } else if (inputHasGate) {
                    GuardRuntime.noteGate("STILL");
                }
                return gated;
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] DATAITEM-GATE-FAILED " + t);
                return null;
            }
        }
        // 2026-11-28：JDK 反射门。
        // AV 的 EntityRemover 用 Method.invoke 找 "sethealth"、用 Field.setBoolean 改所有布尔字段，
        // mixin 完全看不见。这两类调用只可能经过 Method.invoke / Field.set*，所以在这两个 JDK
        // 方法入口插一条检查（抛 IllegalAccessException），不碰其余反射路径。
        if ("java/lang/reflect/Method".equals(className) || "java/lang/reflect/Field".equals(className)) {
            try {
                return injectJdkReflectGuard(className, classfileBuffer);
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] JDK-GATE-FAILED " + className + ": " + t);
                return null;
            }
        }
        Rule rule = rules.get(className);
        // 行为标签：这个类里有方法被判定为"越权且已被拒" → 它的方法体要被换成默认返回。
        boolean quarantined = Quarantine.isTaggedClass(className);
        String[] neutralize = NEUTRALIZE.get(className);
        boolean vanillaGate = isVanillaGateClass(className);
        boolean vanillaBody = hasBodyReplace(className);
        boolean guardedClass = isGuardedEntity(className);
        boolean hostile = isHostile(className) || (isModClass(domain) && !GuardRuntime.isExcludedDotted(className.replace('/', '.')));
        // 2026-12-01：原版类上的"字段写门"。只对下面点名的一两个类生效，
        // 而且只改 PUTFIELD（栈中立，不需要 COMPUTE_FRAMES），不改任何方法调用。
        boolean vanillaField = VANILLA_FIELD_CLASSES.contains(className);
        if (rule == null && neutralize == null && !vanillaGate && !vanillaBody && !guardedClass && !hostile
                && !vanillaField && !quarantined) {
            return null;
        }
        int classHash = Arrays.hashCode(classfileBuffer);
        boolean forced = rule != null || neutralize != null || vanillaGate || vanillaBody || guardedClass
                || quarantined || vanillaField || TRACE.contains(className);
        if (!forced) {
            Integer previous = noPatchHash.get(className);
            if (previous != null && previous == classHash) {
                return null;
            }
            if (hostile && !quarantined && !containsInterestNeedle(classfileBuffer)) {
                noPatchHash.put(className, classHash);
                return null;
            }
        }
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            // 方法入口那条会插入跳转，必须算帧；字段门/探针不改控制流，只用 COMPUTE_MAXS
            // （探针会多压一个常量，max stack 必须重算，但帧可以沿用原类）。
            //
            // 2026-11-12 修：原实现 getCommonSuperClass 恒返回 Object，遇到
            // `catch (any)` 的异常处理器时会把栈上的 Throwable 算成 Object，
            // 运行期 VerifyError（toaru GungnirArcaneCompat.finishNativeHealth 实测）。
            // 这里用实际 ClassLoader 解析继承链；解析不到才退回 Object。
            final ClassLoader hierarchyLoader = loader != null
                    ? loader : SanctuaryTransformer.class.getClassLoader();
            ClassWriter writer = (rule != null || neutralize != null || vanillaGate || vanillaBody)
                    ? new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES) {
                        @Override
                        protected String getCommonSuperClass(String a, String b) {
                            return commonSuperClass(a, b, hierarchyLoader);
                        }
                    }
                    : new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            final int[] patchedMethods = {0};
            final int[] patchedFields = {0};
            final int[] patchedCalls = {0};
            final java.util.Set<String> guardedSeen = new java.util.HashSet<>();
            ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    // 行为标签优先于一切：被标记的方法直接变成空方法体，
                    // 它原来的写法（调方法 / 写字段 / 拆索引 / 摘 transformer）都不会再执行。
                    if (quarantined && Quarantine.isTagged(className, name)) {
                        Quarantine.countNeutered();
                        patchedMethods[0]++;
                        if (PATCH_LOGGED.add("q:" + className + "#" + name + desc)) {
                            GuardRuntime.logNow("[SanctuaryAgent] QUARANTINE-NEUTERED "
                                    + className + "#" + name + desc);
                        }
                        return neutered(mv, desc);
                    }
                    if (guardedClass) {
                        String key = name + desc;
                        String guardKind = GUARDED_REPLACE.get(key);
                        if (guardKind != null) {
                            guardedSeen.add(key);
                            patchedMethods[0]++;
                            return replaceBody(mv, guardKind);
                        }
                    }
                    String bodyKind = vanillaBody ? BODY_REPLACE.get(className + "#" + name + desc) : null;
                    if (bodyKind != null) {
                        patchedMethods[0]++;
                        return bodyGuard(mv, bodyKind, desc);
                    }
                    if (neutralize != null && matchesAny(name, neutralize)) {
                        patchedMethods[0]++;
                        return alwaysReturn(mv, desc);
                    }
                    String gate = VANILLA_GATES.get(className + "#" + name);
                    if (gate != null) {
                        patchedMethods[0]++;
                        mv = vanillaGate(mv, className, name, gate);
                    }
                    if (rule != null && rule.matches(name)) {
                        mv = headPatch(mv, className, name, desc, access, rule, patchedMethods);
                    }
                    if (hostile) {
                        mv = new FieldWriteVisitor(mv, patchedFields, patchedCalls, className, name,
                                !isHostJar(domain));
                    } else if (vanillaField) {
                        // 只做字段门：不碰方法调用，避免在原版类里触发递归/性能问题。
                        mv = new FieldOnlyVisitor(mv, patchedFields);
                    }
                    if (TRACE.contains(className)) {
                        mv = new EntryTraceVisitor(mv, className + "." + name);
                    }
                    return mv;
                }

                @Override
                public void visitEnd() {
                    if (guardedClass) {
                        // GuardedEntity 原本没有覆写 isAlive / isDeadOrDying（走的是 LivingEntity 的）。
                        // 这里补两个覆写，让虚分派直接进我们的实现，绕开父类里 toaru 的 handler。
                        for (java.util.Map.Entry<String, String> entry : GUARDED_ADD.entrySet()) {
                            if (guardedSeen.contains(entry.getKey())) {
                                continue;
                            }
                            String key = entry.getKey();
                            int split = key.indexOf('(');
                            String methodName = key.substring(0, split);
                            String methodDesc = key.substring(split);
                            MethodVisitor generated = super.visitMethod(
                                    Opcodes.ACC_PUBLIC, methodName, methodDesc, null, null);
                            emitSimpleCall(generated, entry.getValue());
                            patchedMethods[0]++;
                        }
                    }
                    super.visitEnd();
                }
            };
            reader.accept(visitor, 0);
            if (patchedMethods[0] == 0 && patchedFields[0] == 0 && patchedCalls[0] == 0) {
                noPatchHash.put(className, classHash);
                return null;
            }
            MODIFIED_CLASSES.add(className);
            noPatchHash.remove(className);
            // 2026-11-21：同一类被反复重打时不要每轮刷一行日志 —— 实测一次启动 26k 行，
            // IO 本身就成了负担。第一次完整打，之后只累计次数。
            if (PATCH_LOGGED.add(className)) {
                GuardRuntime.logVerbose("[SanctuaryAgent] patched " + className
                        + " methods=" + patchedMethods[0] + " fields=" + patchedFields[0]
                        + " calls=" + patchedCalls[0]);
            } else {
                PATCH_COUNTS.merge(className, 1, Integer::sum);
            }
            return writer.toByteArray();
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] transform failed for " + className + ": " + t);
            return null;
        }
    }

    /** 方法入口门：{} */
    private MethodVisitor headPatch(MethodVisitor mv, String className, String name, String desc,
                                    int access, Rule rule, int[] patched) {
        int arg = rule.argZero ? 0 : firstEntityArg(desc, access);
        if (arg < 0) {
            return mv;
        }
        Type ret = Type.getReturnType(desc);
        if (!patchObjectReturns && !rule.objectReturn && ret.getSort() == Type.OBJECT) {
            return mv;
        }
        if (!patchObjectReturns && !rule.objectReturn && ret.getSort() == Type.ARRAY) {
            return mv;
        }
        patched[0]++;
        final int slot = arg;
        final String site = className + "." + name;
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                super.visitVarInsn(Opcodes.ALOAD, slot);
                super.visitLdcInsn(site);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "block",
                        "(Ljava/lang/Object;Ljava/lang/String;)Z", false);
                Label cont = new Label();
                super.visitJumpInsn(Opcodes.IFEQ, cont);
                emitDefaultReturn(super.mv, ret);
                super.visitLabel(cont);
            }
        };
    }

    /** 方法入口探针：只压一个常量、调一次静态方法，栈完全不变。 */
    private static final class EntryTraceVisitor extends MethodVisitor {

        private final String site;

        EntryTraceVisitor(MethodVisitor mv, String site) {
            super(Opcodes.ASM9, mv);
            this.site = site;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            super.visitLdcInsn(site);
            super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "trace",
                    "(Ljava/lang/String;)V", false);
        }
    }

    /**
     * 原版关卡：不管攻击者叫什么名字，最后都要经过这几个方法。
     *
     * <p>不用 mixin —— mixin 是 launcher plugin，被 retransform 就没了；这里是
     * Instrumentation 直接改原版类的字节码，和我们的其它补丁同一层。</p>
     */
    private static final Map<String, String> VANILLA_GATES = new HashMap<>();
    static {
        // 2026-11-11：原版巨型类的 COMPUTE_FRAMES 在 AV 的 retransform 循环里会撞 GC 崩 JVM，全部撤销。
    }

    private static final Map<String, String> VANILLA_UNUSED = new HashMap<>();

    static {
        // 所有"改实体数据"的必经之路（血量、最大生命、位置、自定义数据全走这里）
        // 所有"移除实体"的必经之路
        // 拆索引：不需要 setRemoved，直接把实体从 ClassInstanceMultiMap 里摘掉
        // 任何实体从 NBT 生成（含傀儡物品放出）都会经过这里：先洗掉"假死名单"里的 UUID
        // 反射绕过 hurt 的伤害准入
        // 更里层的索引摘除（EntitySection）
    }

    public static boolean isVanillaGateClass(String className) {
        if (className == null) {
            return false;
        }
        for (String key : VANILLA_GATES.keySet()) {
            if (key.startsWith(className + "#")) {
                return true;
            }
        }
        return false;
    }

    /** 没有原版关卡时，调用方不必再每 20 秒遍历全部已加载类。 */
    public static boolean hasVanillaGates() {
        return !VANILLA_GATES.isEmpty();
    }

    /** 在原版关卡方法入口插一段守卫：返回 true 就直接 return。 */
    private static MethodVisitor vanillaGate(MethodVisitor mv, String className, String name, String kind) {
        String site = className + "#" + name;
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                // tag：静态方法，slot0 就是 CompoundTag，洗一下 UUID 就继续，不做跳转
                if ("tag".equals(kind)) {
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "scrubSpawnTag",
                            "(Ljava/lang/Object;)V", false);
                    return;
                }
                Label cont = new Label();
                super.visitVarInsn(Opcodes.ALOAD, 0);
                if ("data".equals(kind)) {
                    super.visitVarInsn(Opcodes.ALOAD, 1);
                    super.visitVarInsn(Opcodes.ALOAD, 2);
                    super.visitLdcInsn(site);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "guardDataItem",
                            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Z", false);
                } else if ("hurt".equals(kind)) {

                    super.visitVarInsn(Opcodes.FLOAD, 1);

                    super.visitLdcInsn(site);

                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "blockHurt", "(Ljava/lang/Object;FLjava/lang/String;)Z", false);

                    super.visitJumpInsn(Opcodes.IFEQ, cont);

                    super.visitInsn(Opcodes.RETURN);

                    super.visitLabel(cont);

                    return;

                } else if ("index".equals(kind)) {
                    super.visitVarInsn(Opcodes.ALOAD, 1);
                    super.visitLdcInsn(site);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "blockIndexRemoval",
                            "(Ljava/lang/Object;Ljava/lang/String;)Z", false);
                    super.visitJumpInsn(Opcodes.IFEQ, cont);
                    super.visitInsn(Opcodes.ICONST_1);
                    super.visitInsn(Opcodes.IRETURN);
                    super.visitLabel(cont);
                    return;
                } else {
                    super.visitLdcInsn(site);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "blockRemoval",
                            "(Ljava/lang/Object;Ljava/lang/String;)Z", false);
                }
                super.visitJumpInsn(Opcodes.IFEQ, cont);
                super.visitInsn(Opcodes.RETURN);
                super.visitLabel(cont);
            }
        };
    }
    /** 字段写门：{@code PUTFIELD} → {@code LDC site; INVOKESTATIC GuardRuntime.putX(Object, T, String)}。 */
    /**
     * 2026-11-29：这个类的 code source 是不是"宿主"（modulargolems / l2 系列）。
     *
     * <p>用来决定要不要做读侧 UUID 掩码。判据是 <b>jar 位置</b>，不是包名 ——
     * 包名可以伪造（自己 define 一个 {@code dev.xkmc.modulargolems.x.Y} 就行），
     * code source 伪造不了。</p>
     */
    private static boolean isHostJar(java.security.ProtectionDomain domain) {
        try {
            if (domain == null || domain.getCodeSource() == null
                    || domain.getCodeSource().getLocation() == null) {
                return false;
            }
            String loc = domain.getCodeSource().getLocation().toString().toLowerCase();
            return loc.contains("modulargolems") || loc.contains("l2library")
                    || loc.contains("l2itemselector") || loc.contains("l2serial")
                    || loc.contains("mob_weapon_api");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 只改字段写的 visitor（2026-12-01）。
     *
     * <p>用在**原版类**上（例如 {@code SynchedEntityData$DataItem}）：只把
     * {@code PUTFIELD f_135391_} 换成 {@code GuardRuntime.putObject}，
     * 不碰任何方法调用、不插跳转，所以 max stack 不变、不需要 frame 重算。</p>
     */
    private static final class FieldOnlyVisitor extends MethodVisitor {

        private final int[] fields;

        FieldOnlyVisitor(MethodVisitor mv, int[] fields) {
            super(Opcodes.ASM9, mv);
            this.fields = fields;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (opcode == Opcodes.PUTFIELD) {
                String method = FIELD_RULES.get(owner + "." + name);
                if (method != null) {
                    super.visitLdcInsn(owner + "." + name);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, method,
                            fieldDescriptor(descriptor), false);
                    fields[0]++;
                    return;
                }
            }
            super.visitFieldInsn(opcode, owner, name, descriptor);
        }
    }

    private static final class FieldWriteVisitor extends MethodVisitor {
        private final int[] calls; private final int[] fields;
        private final String caller;
        private final String callerMethod;

        FieldWriteVisitor(MethodVisitor mv, int[] fields, int[] calls, String caller, String callerMethod,
                          boolean maskUuid) {
            super(Opcodes.ASM9, mv);
            this.fields = fields; this.calls = calls;
            this.caller = caller;
            this.callerMethod = callerMethod;
            this.maskUuid = maskUuid;
        }

        /** 是否对本类里的 getUUID 调用做读侧掩码（宿主 jar 里为 false）。 */
        private final boolean maskUuid;

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
            String key = owner + "." + name;
            // 读侧掩护：DataItem.value 的读取换成 GuardRuntime.readObject（掩护值）。
            // 只处理 f_135391_ —— 它的消费者都按 Object + instanceof 用，返回 Float 安全；
            // 坐标字段的读取不能这么换（下游会 checkcast 成 Vec3，换类型会 CCE）。
            if (opcode == Opcodes.GETFIELD && key.endsWith(".f_135391_")) {
                super.visitLdcInsn(key);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "readObject",
                        "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;", false);
                calls[0]++;
                return;
            }
            if (opcode == Opcodes.PUTFIELD) {
                String method = FIELD_RULES.get(key);
                if (method != null) {
                    super.visitLdcInsn(key);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, method,
                            fieldDescriptor(desc), false);
                    calls[0]++;
                    return;
                }
            }
            super.visitFieldInsn(opcode, owner, name, desc);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
            String site = owner + "." + name;
            // Generic terminal-call gates.  No mod names: any mod class that calls
            // Field.set / Map.remove / Collection.remove / Iterator.remove goes through
            // GuardRuntime, which decides by "is this a protected entity/key".
            // Skip our own mod classes: their rebuild path is scoped separately and
            // must be able to put entries back.
            if (!caller.startsWith("a_silly_cat/golems_arsenal/")
                    && (opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE
                        || opcode == Opcodes.INVOKESTATIC)) {
                String unsafe = unsafeGuard(owner, name, desc);
                if (unsafe != null) {
                    super.visitLdcInsn(name);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME,
                            unsafe.substring(0, unsafe.indexOf('|')),
                            unsafe.substring(unsafe.indexOf('|') + 1), false);
                    calls[0]++;
                    return;
                }
                // 2026-11-21：反射数组写（Array.set(array,i,null)）与 JVM 转换协议
                // （removeTransformer / addTransformer / redefineClasses）。
                String container = arrayGuard(owner, name, desc);
                if (container != null) {
                    super.visitLdcInsn(site);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME,
                            container.substring(0, container.indexOf('|')),
                            container.substring(container.indexOf('|') + 1), false);
                    calls[0]++;
                    return;
                }
                String instrument = instrumentGuard(owner, name, desc);
                if (instrument != null) {
                    super.visitLdcInsn(site);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME,
                            instrument.substring(0, instrument.indexOf('|')),
                            instrument.substring(instrument.indexOf('|') + 1), false);
                    calls[0]++;
                    return;
                }
                String varHandle = varHandleGuard(owner, name, desc);
                if (varHandle != null) {
                    super.visitLdcInsn(name);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME,
                            varHandle.substring(0, varHandle.indexOf('|')),
                            varHandle.substring(varHandle.indexOf('|') + 1), false);
                    calls[0]++;
                    return;
                }
                String guard = genericCallGuard(opcode, owner, name, desc);
                if (guard != null) {
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, guard,
                            genericCallDescriptor(guard), false);
                    calls[0]++;
                    return;
                }
            }
            // 2026-11-29：读侧 UUID 掩码（拒绝被记录）。
            // 其他 mod 记下的都是会话内稳定、但和解不上的诱饵；他们拿它查实体查不到。
            // 宿主 jar（收回/存档/升级数据）与我们的类不做掩码。
            if (maskUuid && !caller.startsWith("a_silly_cat/golems_arsenal/")
                    && opcode == Opcodes.INVOKEVIRTUAL && "getUUID".equals(name)
                    && "()Ljava/util/UUID;".equals(desc)) {
                super.visitLdcInsn(site);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "readUuid",
                        "(Ljava/lang/Object;Ljava/lang/String;)Ljava/util/UUID;", false);
                calls[0]++;
                return;
            }
            // 读侧掩护：getHealth()/getMaxHealth() 换成 GuardRuntime.readFloat（线程级判定）。
            if (opcode == Opcodes.INVOKEVIRTUAL && "()F".equals(desc)
                    && ("getHealth".equals(name) || "getMaxHealth".equals(name))) {
                super.visitLdcInsn(site);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "readFloat",
                        "(Ljava/lang/Object;Ljava/lang/String;)F", false);
                calls[0]++;
                return;
            }
            // 统一入口门：把敏感方法调用换成带"调用方身份"的静态调用。
            // 栈中立 —— 原参数不动，只多压 caller / callerMethod / site 三个常量。
            String guard = null;
            String guardDesc = null;
            if (opcode == Opcodes.INVOKEVIRTUAL) {
                if ("setHealth".equals(name) && "(F)V".equals(desc)) {
                    guard = "callSetHealth";
                    guardDesc = "(Ljava/lang/Object;FLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
                } else if (("setRemoved".equals(name) || "remove".equals(name))
                        && "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V".equals(desc)) {
                    guard = "setRemoved".equals(name) ? "callSetRemoved" : "callRemove";
                    guardDesc = "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
                } else if (("discard".equals(name) || "m_146870_".equals(name)) && "()V".equals(desc)) {
                    // MCreator-style boss (pigzilla): entity.discard() -> remove(DISCARDED) -> setRemoved,
                    // all inside vanilla classes, invisible to the mod-callsite gate.
                    guard = "callDiscard";
                    guardDesc = "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
                } else if ("kill".equals(name) && "()V".equals(desc)) {
                    guard = "callKill";
                    guardDesc = "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
                } else if ("die".equals(name)
                        && "(Lnet/minecraft/world/damagesource/DamageSource;)V".equals(desc)) {
                    guard = "callDie";
                    guardDesc = "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
                }
            }
            if (guard != null) {
                super.visitLdcInsn(caller);
                super.visitLdcInsn(callerMethod);
                super.visitLdcInsn(site);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, guard, guardDesc, false);
                calls[0]++;
                return;
            }
            super.visitMethodInsn(opcode, owner, name, desc, itf);
        }
    }

    /**
     * 方法体前置门：只在**受保护傀儡**上生效，其它实体完全走原逻辑。
     *
     * <p>2026-11-22 事故：先前版本把整个方法体替换成 {@code GuardRuntime.healthOrRaw(this)}，
     * 而 1.20.1 的 {@code LivingEntity} <b>没有 health 字段</b>（血量在
     * {@code SynchedEntityData} 的 {@code f_20961_} 里）。于是所有实体都读到 0.0F，
     * 玩家当场被判定死亡。这里改成：</p>
     *
     * <pre>
     *   if (GuardRuntime.isSealed(this)) return GuardRuntime.&lt;接管实现&gt;(this, ...);
     *   // ↓ 原方法体原样保留（包括 toaru 注入进来的 HEAD handler）
     * </pre>
     *
     * <p>我们的指令插在最前面，所以受保护傀儡在 toaru 的 handler 之前就返回；
     * 非傀儡实体一个字都不用改。</p>
     */
    private static MethodVisitor bodyGuard(MethodVisitor mv, String kind, String desc) {
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                Label cont = new Label();
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "isSealed",
                        "(Ljava/lang/Object;)Z", false);
                super.visitJumpInsn(Opcodes.IFEQ, cont);
                super.visitVarInsn(Opcodes.ALOAD, 0);
                int slot = 1;
                for (Type type : Type.getArgumentTypes(desc)) {
                    super.visitVarInsn(type.getOpcode(Opcodes.ILOAD), slot);
                    slot += type.getSize();
                }
                switch (kind) {
                    case "health" -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "healthOrRaw",
                                "(Ljava/lang/Object;)F", false);
                        super.visitInsn(Opcodes.FRETURN);
                    }
                    case "alive" -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "aliveOrRaw",
                                "(Ljava/lang/Object;)Z", false);
                        super.visitInsn(Opcodes.IRETURN);
                    }
                    case "dead" -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "deadOrDyingOrRaw",
                                "(Ljava/lang/Object;)Z", false);
                        super.visitInsn(Opcodes.IRETURN);
                    }
                    case "sethealth" -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "setHealthGuarded",
                                "(Ljava/lang/Object;F)V", false);
                        super.visitInsn(Opcodes.RETURN);
                    }
                    default -> {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, "healthOrRaw",
                                "(Ljava/lang/Object;)F", false);
                        super.visitInsn(Opcodes.FRETURN);
                    }
                }
                super.visitLabel(cont);
            }
        };
    }

    /**
     * 反射数组写：{@code Array.set(Object,int,Object)} → {@code GuardRuntime.arraySet(...)}。
     *
     * <p>Purge 系清容器时会先 {@code Unsafe.objectFieldOffset(ArrayList#elementData)} 拿到数组，
     * 再 {@code Array.set(backing, i, null)} 抹引用。receiver 是数组不是实体，实体级判定看不见。</p>
     */
    private static String arrayGuard(String owner, String name, String desc) {
        if ("java/lang/reflect/Array".equals(owner) && "set".equals(name)
                && "(Ljava/lang/Object;ILjava/lang/Object;)V".equals(desc)) {
            return "arraySet|(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/String;)V";
        }
        return null;
    }

    /**
     * JVM 转换协议门：mod 类不得在运行时摘/加 transformer，也不得 redefine。
     *
     * <p>{@code RedefineClasses} 按规范不重跑 {@code ClassFileTransformer}，所以它是把
     * 我们所有字节码门一次性抹掉的最短路径；{@code removeTransformer} 同理。</p>
     */
    private static String instrumentGuard(String owner, String name, String desc) {
        if (!"java/lang/instrument/Instrumentation".equals(owner)) {
            return null;
        }
        return switch (name + desc) {
            case "addTransformer(Ljava/lang/instrument/ClassFileTransformer;)V" ->
                    "instrumentAdd|(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)V";
            case "addTransformer(Ljava/lang/instrument/ClassFileTransformer;Z)V" ->
                    "instrumentAddRetransform|(Ljava/lang/Object;Ljava/lang/Object;ZLjava/lang/String;)V";
            case "removeTransformer(Ljava/lang/instrument/ClassFileTransformer;)Z" ->
                    "instrumentRemove|(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Z";
            case "redefineClasses([Ljava/lang/instrument/ClassDefinition;)V" ->
                    "instrumentRedefine|(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)V";
            case "retransformClasses([Ljava/lang/Class;)V" ->
                    "instrumentRetransform|(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)V";
            default -> null;
        };
    }

    /** Unsafe / VarHandle 写调用点：返回 "wrapper|descriptor"，null 表示不处理。 */
    private static String unsafeGuard(String owner, String name, String desc) {
        if (!"sun/misc/Unsafe".equals(owner) && !"jdk/internal/misc/Unsafe".equals(owner)) {
            return null;
        }
        Type[] args = Type.getArgumentTypes(desc);
        if (args.length < 3 || args[0].getSort() != Type.OBJECT || args[1].getSort() != Type.LONG) {
            return null;
        }
        boolean cas = name.startsWith("compareAndSwap");
        boolean put = name.startsWith("put");
        if (!cas && !put) {
            return null;
        }
        String suffix = unsafeSuffix(args[2]);
        if (suffix == null) {
            return null;
        }
        Type[] wrapperArgs = new Type[args.length + 2];
        wrapperArgs[0] = Type.getObjectType("java/lang/Object"); // unsafe
        wrapperArgs[1] = args[0];                               // target
        wrapperArgs[2] = args[1];                               // offset
        for (int i = 2; i < args.length; i++) {
            wrapperArgs[i + 1] = args[i];
        }
        wrapperArgs[wrapperArgs.length - 1] = Type.getObjectType("java/lang/String");
        Type ret = cas ? Type.BOOLEAN_TYPE : Type.VOID_TYPE;
        String wrapper = cas ? "unsafeCompareAndSwap" + suffix : "unsafePut" + suffix;
        return wrapper + "|" + Type.getMethodDescriptor(ret, wrapperArgs);
    }

    private static String unsafeSuffix(Type type) {
        return switch (type.getSort()) {
            case Type.OBJECT, Type.ARRAY -> "Object";
            case Type.INT -> "Int";
            case Type.LONG -> "Long";
            case Type.FLOAT -> "Float";
            case Type.DOUBLE -> "Double";
            case Type.BOOLEAN -> "Boolean";
            case Type.BYTE -> "Byte";
            case Type.SHORT -> "Short";
            case Type.CHAR -> "Char";
            default -> null;
        };
    }

    private static String varHandleGuard(String owner, String name, String desc) {
        if (!"java/lang/invoke/VarHandle".equals(owner)) {
            return null;
        }
        if (("set".equals(name) || "setVolatile".equals(name)
                || "setOpaque".equals(name) || "setRelease".equals(name))
                && "([Ljava/lang/Object;)V".equals(desc)) {
            return "varHandleSet|(Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/String;)V";
        }
        if ("compareAndSet".equals(name) && "([Ljava/lang/Object;)Z".equals(desc)) {
            return "varHandleCompareAndSet|(Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/String;)Z";
        }
        if (("getAndSet".equals(name) || "getAndSetAcquire".equals(name)
                || "getAndSetRelease".equals(name)) && "([Ljava/lang/Object;)Ljava/lang/Object;".equals(desc)) {
            return "varHandleGetAndSet|(Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;";
        }
        return null;
    }

    /** Map the generic terminal calls to a GuardRuntime entry point. */
    private static String genericCallGuard(int opcode, String owner, String name, String desc) {
        if ("java/lang/reflect/Field".equals(owner) && "set".equals(name)) {
            return switch (desc) {
                case "(Ljava/lang/Object;Ljava/lang/Object;)V" -> "reflectSet";
                case "(Ljava/lang/Object;Z)V" -> "reflectSetBoolean";
                case "(Ljava/lang/Object;I)V" -> "reflectSetInt";
                case "(Ljava/lang/Object;F)V" -> "reflectSetFloat";
                case "(Ljava/lang/Object;D)V" -> "reflectSetDouble";
                case "(Ljava/lang/Object;J)V" -> "reflectSetLong";
                default -> null;
            };
        }
        if ("put".equals(name) && isMapOwner(owner)
                && "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;".equals(desc)) {
            return "mapPut";   // 2026-11-30: 记录拒绝（墓碑/死亡名单/去重表）
        }
        if ("add".equals(name) && isCollectionOwner(owner) && "(Ljava/lang/Object;)Z".equals(desc)) {
            return "collectionAdd";
        }
        if (!"remove".equals(name)) {
            return null;
        }
        if ("java/util/Iterator".equals(owner) && "()V".equals(desc)) {
            return "iteratorRemove";
        }
        if (isIntMapOwner(owner)) {
            if ("(I)Ljava/lang/Object;".equals(desc)) {
                return "mapRemoveInt";
            }
            if ("(ILjava/lang/Object;)Z".equals(desc)) {
                return "mapRemoveIntBool";
            }
        }
        if (isMapOwner(owner) && "(Ljava/lang/Object;)Ljava/lang/Object;".equals(desc)) {
            return "mapRemove";
        }
        if (isCollectionOwner(owner) && "(Ljava/lang/Object;)Z".equals(desc)) {
            return "collectionRemove";
        }
        return null;
    }

    private static String genericCallDescriptor(String guard) {
        return switch (guard) {
            case "reflectSet" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V";
            case "reflectSetBoolean" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;Z)V";
            case "reflectSetInt" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;I)V";
            case "reflectSetFloat" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;F)V";
            case "reflectSetDouble" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;D)V";
            case "reflectSetLong" -> "(Ljava/lang/reflect/Field;Ljava/lang/Object;J)V";
            case "mapRemove" -> "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
            case "mapRemoveInt" -> "(Ljava/lang/Object;I)Ljava/lang/Object;";
            case "mapRemoveIntBool" -> "(Ljava/lang/Object;ILjava/lang/Object;)Z";
            case "collectionRemove" -> "(Ljava/lang/Object;Ljava/lang/Object;)Z";
            case "iteratorRemove" -> "(Ljava/lang/Object;)V";
            case "mapPut" -> "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
            case "collectionAdd" -> "(Ljava/lang/Object;Ljava/lang/Object;)Z";
            default -> "(Ljava/lang/Object;)V";
        };
    }

    private static boolean isIntMapOwner(String owner) {
        return owner != null && (owner.endsWith("Int2ObjectMap")
                || owner.endsWith("Int2ObjectOpenHashMap")
                || owner.endsWith("Int2ObjectLinkedOpenHashMap"));
    }

    private static boolean isMapOwner(String owner) {
        return "java/util/Map".equals(owner)
                || "java/util/HashMap".equals(owner)
                || "java/util/LinkedHashMap".equals(owner)
                || owner.endsWith("Int2ObjectMap");
    }

    private static boolean isCollectionOwner(String owner) {
        return "java/util/Collection".equals(owner)
                || "java/util/List".equals(owner)
                || "java/util/Set".equals(owner)
                || "java/util/ArrayList".equals(owner)
                || "java/util/HashSet".equals(owner);
    }

    /** 栈上的实际类型：布尔/字节/字符/短整型都退化成 I。 */
    private static String fieldDescriptor(String desc) {        char c = desc.charAt(0);
        String type = switch (c) {
            case 'Z', 'B', 'C', 'S', 'I' -> "I";
            case 'J' -> "J";
            case 'F' -> "F";
            case 'D' -> "D";
            default -> "Ljava/lang/Object;";
        };
        return "(Ljava/lang/Object;" + type + "Ljava/lang/String;)V";
    }

    /** 用转换目标自己的 ClassLoader 解析继承链；解析不到时退回 Object（保持旧行为）。 */
    private static String commonSuperClass(String a, String b, ClassLoader loader) {
        if (a == null || b == null || a.equals(b)) {
            return a == null ? "java/lang/Object" : a;
        }
        String cacheKey = System.identityHashCode(loader) + "|" + a + "|" + b;
        String cached = COMMON_SUPER_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        String result = "java/lang/Object";
        try {
            Class<?> ca = resolveClass(a, loader);
            Class<?> cb = resolveClass(b, loader);
            if (ca.isAssignableFrom(cb)) {
                result = a;
            } else if (cb.isAssignableFrom(ca)) {
                result = b;
            } else if (ca.isInterface() || cb.isInterface()) {
                result = "java/lang/Object";
            } else {
                Class<?> c = ca;
                do {
                    c = c.getSuperclass();
                } while (c != null && !c.isAssignableFrom(cb));
                if (c != null) {
                    result = c.getName().replace('.', '/');
                }
            }
        } catch (Throwable ignored) {
        }
        COMMON_SUPER_CACHE.put(cacheKey, result);
        return result;
    }

    private static Class<?> resolveClass(String internalName, ClassLoader loader) throws ClassNotFoundException {
        String key = System.identityHashCode(loader) + "|" + internalName;
        Class<?> cached = CLASS_RESOLVE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Class<?> resolved = Class.forName(internalName.replace('/', '.'), false, loader);
        CLASS_RESOLVE_CACHE.put(key, resolved);
        return resolved;
    }

    /** Slot of the first parameter whose type lives in net/minecraft/world/entity/. */
    private static int firstEntityArg(String desc, int access) {
        boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
        int slot = isStatic ? 0 : 1;
        Type[] args = Type.getArgumentTypes(desc);
        for (Type type : args) {
            if (type.getSort() == Type.OBJECT) {
                String name = type.getInternalName();
                // Player 也是 net/minecraft/world/entity/ 下；VanSh.onLeftClickEntity 的
                // 参数顺序是 (ItemStack, Player, Entity)，不能把 Player 当目标。
                if (name.startsWith("net/minecraft/world/entity/")
                        && !name.startsWith("net/minecraft/world/entity/player/")) {
                    return slot;
                }
            }
            slot += type.getSize();
        }
        return -1;
    }

    private static void emitDefaultReturn(MethodVisitor mv, Type ret) {
        switch (ret.getSort()) {
            case Type.VOID -> mv.visitInsn(Opcodes.RETURN);
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                mv.visitInsn(Opcodes.ICONST_0);
                mv.visitInsn(Opcodes.IRETURN);
            }
            case Type.LONG -> {
                mv.visitInsn(Opcodes.LCONST_0);
                mv.visitInsn(Opcodes.LRETURN);
            }
            case Type.FLOAT -> {
                mv.visitInsn(Opcodes.FCONST_0);
                mv.visitInsn(Opcodes.FRETURN);
            }
            case Type.DOUBLE -> {
                mv.visitInsn(Opcodes.DCONST_0);
                mv.visitInsn(Opcodes.DRETURN);
            }
            default -> {
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitInsn(Opcodes.ARETURN);
            }
        }
    }
}