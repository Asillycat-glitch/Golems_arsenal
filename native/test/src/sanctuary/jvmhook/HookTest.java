package sanctuary.jvmhook;

import sanctuary.agent.GuardRuntime;
import sanctuary.agent.NativeLoader;

/**
 * 离线验收：在没有 Minecraft、没有 agent 的普通 JVM 里，验证
 * {@code sanctuary_jvmhook.c} 的"直写检测"确实生效。
 *
 * <p>跑的是真链路：{@code HookTest.writeFloat} 在 C 里调 {@code (*env)->SetFloatField}，
 * 走的是 <b>install() 已打过补丁的那张全局 JNI 表</b> → 桩 → {@code GuardRuntime.nativeFieldWrite}
 * → 允许/丢弃。所以它能证明"表被替换了""回调确实进了 Java""拒绝时值真的没变"。</p>
 *
 * <p>退出码：0 = 全部断言通过；1 = 有断言失败（脚本据此判定）。</p>
 */
public final class HookTest {

    private static int failures;

    private HookTest() {
    }

    private static native int writeFloat(Object target, String field, float value);

    private static native int writeDouble(Object target, String field, double value);

    private static native int writeObject(Object target, String field, Object value);

    private static native int readFloat(Object target, String field, float[] out);

    private static native int readDouble(Object target, String field, double[] out);

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: java sanctuary.jvmhook.HookTest <path-to-arcane>");
            System.exit(2);
        }
        String dll = args[0];
        System.out.println("[test] dll=" + dll + " bytes=" + new java.io.File(dll).length());
        System.load(dll);
        System.out.println("[test] System.load ok");

        // ---- 0) 对照组：install() 之前，同一条 JNI 写必须直接生效 ----
        Target pre = new Target();
        writeFloat(pre, "f", 7.0f);
        check("pre-install: 表未被替换（写直接生效）", readFloat(pre, "f") == 7.0f,
                "value=" + readFloat(pre, "f"));
        writeFloat(pre, "f", 1.0f);

        int install = NativeLoader.install();
        check("install()==1", install == 1, "code=" + install);
        check("gate()==1 (JVMTI 表门已装)", NativeLoader.gate() == 1, "gate=" + NativeLoader.gate());

        int vault = NativeLoader.vaultInit();
        int vaultOk = vault == 1 ? NativeLoader.vaultSelfTest() : -1;
        check("vault init/selftest", vault == 1 && vaultOk == 1, "init=" + vault + " selftest=" + vaultOk);

        int caps = NativeLoader.jvmtiProbe();
        check("jvmtiProbe 可调用", caps >= 0, "caps=0x" + Integer.toHexString(caps));

        Target t = new Target();

        // ---- 1) 拒绝：JNI 写必须被丢弃 ----
        GuardRuntime.allow = false;
        int before = NativeLoader.blocked();
        writeFloat(t, "f", 42.0f);
        writeDouble(t, "d", 42.0d);
        writeObject(t, "o", "denied");
        check("deny: float 未被改写", readFloat(t, "f") == 1.0f, "value=" + readFloat(t, "f"));
        check("deny: double 未被改写", readDouble(t, "d") == 2.0d, "value=" + readDouble(t, "d"));
        check("deny: object 未被改写", t.o.equals("seed"), "value=" + t.o);
        check("deny: blocked 计数 +3", NativeLoader.blocked() - before == 3,
                "blocked=" + NativeLoader.blocked() + " before=" + before);
        check("deny: lastSite=jni.SetObjectField",
                "jni.SetObjectField".equals(NativeLoader.lastSite()),
                "lastSite=" + NativeLoader.lastSite());
        check("deny: 回调确实进了 Java", GuardRuntime.asked >= 3, "asked=" + GuardRuntime.asked);

        // ---- 2) 允许：同一条路必须放行 ----
        GuardRuntime.allow = true;
        int blockedAfterDeny = NativeLoader.blocked();
        writeFloat(t, "f", 42.0f);
        writeDouble(t, "d", 42.0d);
        writeObject(t, "o", "allowed");
        check("allow: float 已改写", readFloat(t, "f") == 42.0f, "value=" + readFloat(t, "f"));
        check("allow: double 已改写", readDouble(t, "d") == 42.0d, "value=" + readDouble(t, "d"));
        check("allow: object 已改写", t.o.equals("allowed"), "value=" + t.o);
        check("allow: blocked 不再增长", NativeLoader.blocked() == blockedAfterDeny,
                "blocked=" + NativeLoader.blocked());

        // ---- 3) C5：表项巡检 ----
        check("C5: 装好后两张表都完好",
                NativeLoader.tableIntact() == 1 && NativeLoader.jniTableIntact() == 1,
                "jvmti=" + NativeLoader.tableIntact() + " jni=" + NativeLoader.jniTableIntact());
        NativeLoader.testBreakTables();
        check("C5: 被换回原始指针后能发现",
                NativeLoader.tableIntact() == 0 && NativeLoader.jniTableIntact() == 0,
                "jvmti=" + NativeLoader.tableIntact() + " jni=" + NativeLoader.jniTableIntact());
        int repaired = NativeLoader.repairTables();
        check("C5: repair 后恢复",
                repaired == 1 && NativeLoader.jniTableIntact() == 1,
                "repaired=" + repaired + " jni=" + NativeLoader.jniTableIntact());

        // ---- 4) C4：UUID 金库（双副本 + 校验和）----
        long hi = 0x0123456789ABCDEFL;
        long lo = 0x1122334455667788L;
        check("C4: 写入后命中",
                NativeLoader.vaultPutUuid(hi, lo) == 1 && NativeLoader.vaultHasUuid(hi, lo) == 1,
                "count=" + NativeLoader.vaultUuidCount());
        check("C4: 自检（篡改检测 + 影子恢复）", NativeLoader.vaultUuidSelfTest() == 1,
                "selftest=" + NativeLoader.vaultUuidSelfTest());
        check("C4: 删除后不再命中",
                NativeLoader.vaultForgetUuid(hi, lo) == 1 && NativeLoader.vaultHasUuid(hi, lo) == 0,
                "count=" + NativeLoader.vaultUuidCount());
        check("C4: 篡改计数可读", NativeLoader.vaultUuidTamper() >= 1,
                "tamper=" + NativeLoader.vaultUuidTamper());

        // ---- 5) 诊断串 ----
        String diag = NativeLoader.diag();
        System.out.println("[test] diag: " + diag);
        check("diag 非空", diag != null && !diag.isEmpty(), "diag=" + diag);
        check("diag 含 installed=1", diag != null && diag.contains("installed=1"), diag);
        check("diag 含 gate=1", diag != null && diag.contains("gate=1"), diag);

        System.out.println("[test] allowed=" + NativeLoader.allowed()
                + " blocked=" + NativeLoader.blocked()
                + " asked=" + GuardRuntime.asked
                + " vaultTamper=" + NativeLoader.vaultTamper());
        if (failures == 0) {
            System.out.println("TEST_OK");
            System.exit(0);
        }
        System.out.println("TEST_FAILED failures=" + failures);
        System.exit(1);
    }

    private static float readFloat(Target t, String field) {
        float[] out = new float[1];
        return readFloat(t, field, out) == 0 ? out[0] : Float.NaN;
    }

    private static double readDouble(Target t, String field) {
        double[] out = new double[1];
        return readDouble(t, field, out) == 0 ? out[0] : Double.NaN;
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            System.out.println("  PASS " + name);
        } else {
            failures++;
            System.out.println("  FAIL " + name + "  (" + detail + ")");
        }
    }

    /** 被写入的目标：三个字段各覆盖一种 JNI 写入口。 */
    public static final class Target {
        public float f = 1.0f;
        public double d = 2.0d;
        public Object o = "seed";
    }
}
