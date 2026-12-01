package sanctuary.agent;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 从 agent jar 里取出自带的原生 hook（{@code /sanctuary-win-x86_64.arcane}）并装进进程。
 *
 * <p>和 AV 的 {@code jvmHook-*.arcane} 是同一种做法：原生库跟着 jar 走，运行时落到临时文件
 * 再 {@code System.load}，不要求用户装任何东西。加载后由 {@code Agent_OnAttach}/install
 * 把 JNI 函数表里的 {@code SetObjectField/SetFloatField/SetDoubleField} 换成我们的桩。</p>
 *
 * <p>原生库只依赖 jvm.dll，且所有失败都吞掉 —— 装不上时 Java 侧的防线照常工作。</p>
 */
public final class NativeLoader {

    private static final String[] CANDIDATES = {
            "/sanctuary-win-x86_64.arcane",
            "/native/sanctuary-win-x86_64.arcane"
    };

    private static boolean loaded;
    private static boolean installed;

    private NativeLoader() {
    }

    /** 由 SanctuaryAgent.start() 调用。 */
    public static synchronized void installQuietly() {
        if (loaded) {
            return;
        }
        try {
            if (!isWindows()) {
                GuardRuntime.log("[SanctuaryAgent] native hook not available on this OS");
                return;
            }
            Path dll = extract();
            if (dll == null) {
                GuardRuntime.log("[SanctuaryAgent] native payload missing from agent jar");
                return;
            }
            System.load(dll.toAbsolutePath().toString());
            loaded = true;
            // C4：先挂金库门面，之后 mod 侧 protect()/forget() 才会同时写 native。
            try {
                GuardRuntime.setUuidVault(UUID_VAULT);
            } catch (Throwable ignored) {
            }
            // JNI 绑定的是本类的 native 方法；装表在 DLL 里做。
            // 2026-11-30: 真的调用 install()。JNI 表门（SetObjectField/SetFloatField/SetDoubleField）
            // 早就写在 DLL 里了，但这里一直是 code = -1 / installed = false，等于从来没上线过 ——
            // 日志里每一局都是 native hook loaded=true installed=false 就是这个原因。
            // 关掉：-Dsanctuary.jnitable=false
            int code = -1;
            try {
                if (!"false".equalsIgnoreCase(System.getProperty("sanctuary.jnitable", "true"))) {
                    code = install();
                }
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] native install threw: " + t);
            }
            installed = code == 1;
            // 2026-12-01：mod 侧读 diag 时现场问一次 DLL，而不是看安装时的旧快照
            // （否则 deny 计数永远显示 0，看起来像表门没工作）。
            try {
                GuardRuntime.setNativeDiagSupplier(NativeLoader::diagSnapshot);
            } catch (Throwable ignored) {
            }
            // 2026-12-01：install() 现在会先拿 JavaVM，再装 JVMTI 表门。
            // 以前 g_vm 恒 NULL → 表门恒 -31，而且返回值被忽略，日志里看不出来。
            GuardRuntime.log("[SanctuaryAgent] native install code=" + code + " gate=" + gateQuietly());
            publishDiag();
            // 2026-11-26: 金库和 JVMTI 探针不依赖 install()。
            // 原来这两块被 if (code == 1) 包着，而 code 恒为 -1（故意不调 install()），
            // 于是 vaultInit / vaultSelfTest / jvmtiProbe 从来没执行过 ——
            // DLL 里写了、日志里从没出现，就是这个原因。
            //
            // 金库只是 VirtualAlloc 一块只读内存 + 装 VEH；
            // jvmtiProbe 只调 GetPotentialCapabilities（不申请能力、不 hook 任何东西）。
            // 两者都无副作用，可以无条件执行。
            try {
                int vault = vaultInit();
                int selftest = vault == 1 ? vaultSelfTest() : -1;
                GuardRuntime.log("[SanctuaryAgent] memory vault init=" + vault + " selftest=" + selftest);
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] memory vault failed: " + t);
            }
            try {
                int caps = jvmtiProbe();
                GuardRuntime.log("[SanctuaryAgent] jvmti caps=0x" + Integer.toHexString(caps)
                        + " redefine=" + ((caps & 1) != 0)
                        + " retransform=" + ((caps & 2) != 0)
                        + " fieldWatch=" + ((caps & 4) != 0));
            } catch (Throwable t) {
                GuardRuntime.log("[SanctuaryAgent] jvmti probe failed: " + t);
            }
            GuardRuntime.log("[SanctuaryAgent] native hook loaded=" + loaded + " installed=" + installed);
            publishDiag();
        } catch (Throwable t) {
            GuardRuntime.log("[SanctuaryAgent] native hook failed: " + t);
        }
    }

    /** DLL 导出：Java_sanctuary_agent_NativeLoader_install。 */
    private static native int install();

    // ---- 内存防火墙（金库） ----
    private static native int vaultInit();
    private static native int vaultSelfTest();
    private static native int vaultTamper();

    // ---- C4：受保护 UUID 金库（2026-12-01）----
    private static native int vaultPutUuid(long hi, long lo);

    private static native int vaultHasUuid(long hi, long lo);

    private static native int vaultForgetUuid(long hi, long lo);

    private static native int vaultUuidCount();

    private static native int vaultUuidTamper();

    private static native int vaultUuidSelfTest();

    /** JVMTI 能力探针：bit0=redefine, bit1=retransform, bit2=field watch. */
    private static native int jvmtiProbe();

    public static int vaultTamperCount() { try { return installed ? vaultTamper() : -1; } catch (Throwable t) { return -1; } }

    /** DLL 导出：被丢弃的 native 字段写次数。 */
    private static native int blocked();

    // ---- 诊断（2026-12-01）----
    // 这四个导出就是"连 diag 都没有"的补丁：DLL 里早就有计数，
    // 但 blockedCount()/jvmtiDenied() 在 Java 侧没有任何调用点，日志里永远看不到。

    /** 放行的 JNI 字段写次数。 */
    private static native int allowed();

    /** JVMTI 表门状态：1=已装，负值=失败码（-31 拿不到 JavaVM，-32 拿不到 jvmtiEnv …）。 */
    private static native int gate();

    /** 最近一次 JNI 字段写问的是哪个入口（jni.SetFloatField …）。 */
    private static native String lastSite();

    /** DLL 自报的一行诊断（含安装码、允许/拒绝、表门状态、vm 是否拿到）。 */
    private static native String diag();

    public static int blockedCount() {
        try { return installed ? blocked() : 0; } catch (Throwable t) { return 0; }
    }

    public static int allowedCount() {
        try { return installed ? allowed() : 0; } catch (Throwable t) { return 0; }
    }

    /** 表门状态；DLL 没加载或符号缺失时返回 -9。 */
    public static int gateStatus() {
        try { return loaded ? gate() : 0; } catch (Throwable t) { return -9; }
    }

    // ---- C5：表项巡检（2026-12-01）----

    private static native int tableIntact();

    private static native int jniTableIntact();

    private static native int repairTables();

    /**
     * 每轮自检调用：两张表有一张被换回原始指针 → 重新装并计一次。
     *
     * <p>为什么需要：我们换掉的表项本身也是可写内存，对手可以再换回去。
     * 表门"装上了"不是一次性事实，需要能被复查。</p>
     */
    public static void patrolTables() {
        if (!loaded) {
            return;
        }
        try {
            int jvmti = tableIntact();
            int jni = jniTableIntact();
            if (jvmti == 0 || jni == 0) {
                int fixed = repairTables();
                tableTampered++;
                GuardRuntime.log("[SanctuaryAgent] TABLE-TAMPERED jvmti=" + jvmti
                        + " jni=" + jni + " repaired=" + fixed + " count=" + tableTampered);
                publishDiag();
            }
        } catch (Throwable ignored) {
        }
    }

    private static long tableTampered;

    public static long tableTampered() {
        return tableTampered;
    }

    public static String tablesLine() {
        if (!loaded) {
            return "tables=off";
        }
        try {
            return "tables{jvmti=" + tableIntact() + " jni=" + jniTableIntact()
                    + " tampered=" + tableTampered + "}";
        } catch (Throwable t) {
            return "tables=?";
        }
    }

    /**
     * C4：native 侧 UUID 金库的 Java 门面。
     *
     * <p>由 GuardRuntime 在 protect/forget/isProtected 时调用；Java 集合只是缓存，
     * native 里那份才是"对手清空 Java 集合之后还能回答"的权威。</p>
     */
    private static final GuardRuntime.UuidVault UUID_VAULT = new GuardRuntime.UuidVault() {
        @Override
        public boolean has(java.util.UUID id) {
            if (!loaded || id == null) {
                return false;
            }
            try {
                return vaultHasUuid(id.getMostSignificantBits(), id.getLeastSignificantBits()) == 1;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public void put(java.util.UUID id) {
            if (!loaded || id == null) {
                return;
            }
            try {
                vaultPutUuid(id.getMostSignificantBits(), id.getLeastSignificantBits());
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void forget(java.util.UUID id) {
            if (!loaded || id == null) {
                return;
            }
            try {
                vaultForgetUuid(id.getMostSignificantBits(), id.getLeastSignificantBits());
            } catch (Throwable ignored) {
            }
        }

        @Override
        public int count() {
            if (!loaded) {
                return -1;
            }
            try {
                return vaultUuidCount();
            } catch (Throwable t) {
                return -2;
            }
        }
    };

    public static GuardRuntime.UuidVault uuidVault() {
        return UUID_VAULT;
    }

    public static int uuidVaultTamperCount() {
        try {
            return loaded ? vaultUuidTamper() : -1;
        } catch (Throwable t) {
            return -2;
        }
    }

    public static int uuidVaultSelfTest() {
        try {
            return loaded ? vaultUuidSelfTest() : -1;
        } catch (Throwable t) {
            return -2;
        }
    }

    private static String gateQuietly() {
        int g = gateStatus();
        return g == 1 ? "installed" : String.valueOf(g);
    }

    /** 一行状态：给 /ga guard diag 与 agent 日志用。 */
    public static String statusLine() {
        if (!loaded) {
            return "native=off";
        }
        try {
            return "native=on installed=" + installed
                    + " blocked=" + blockedCount()
                    + " allowed=" + allowedCount()
                    + " gate=" + gateQuietly()
                    + " last=" + lastSite()
                    + " " + tablesLine();
        } catch (Throwable t) {
            return "native=on diag-unavailable(" + t.getClass().getSimpleName() + ")";
        }
    }

    /** DLL 原始诊断串；不可用时返回原因。 */
    public static String diagLine() {
        if (!loaded) {
            return "native=off";
        }
        try {
            return diag();
        } catch (Throwable t) {
            return "native=on diag-unavailable(" + t.getClass().getSimpleName() + ")";
        }
    }

    /**
     * 把最新状态推给 bootstrap 层的 {@code GuardRuntime}，让 mod 侧（活在另一个
     * classloader 里）也能读到 —— mod 反射不到 agent jar 里的类，但能看到 bootstrap 的类。
     */
    public static void publishDiag() {
        try {
            GuardRuntime.setNativeDiag(diagSnapshot());
        } catch (Throwable ignored) {
        }
    }

    /** 现场读一次 DLL（供 GuardRuntime 的 supplier 调用）。 */
    public static String diagSnapshot() {
        return statusLine() + " | " + diagLine();
    }

    public static boolean isInstalled() {
        return installed;
    }

    private static Path extract() {
        for (String name : CANDIDATES) {
            try (InputStream in = NativeLoader.class.getResourceAsStream(name)) {
                if (in == null) {
                    continue;
                }
                Path tmp = Files.createTempFile("sanctuary-jvmhook-", ".dll");
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                tmp.toFile().deleteOnExit();
                return tmp;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
