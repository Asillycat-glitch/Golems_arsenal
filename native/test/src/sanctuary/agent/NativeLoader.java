package sanctuary.agent;

/**
 * 测试桩（native/test 专用）：与真实 {@code NativeLoader} 的 native 声明保持一致。
 *
 * <p>JNI 按 {@code Java_sanctuary_agent_NativeLoader_<method>} 查符号，
 * 所以类名/方法名必须与 DLL 导出一致；实现体不参与绑定。</p>
 */
public final class NativeLoader {

    private NativeLoader() {
    }

    public static native int install();

    public static native int blocked();

    public static native int jvmtiBlocked();

    /** C5：JVMTI 表项是否仍指向我们的 hook（1=好，0=被换回，-1=不可用）。 */
    public static native int tableIntact();

    /** C5：JNI 表项是否仍指向我们的 hook。 */
    public static native int jniTableIntact();

    /** C5：重新装表，返回 JVMTI 表状态。 */
    public static native int repairTables();

    /** 测试专用：把两张表恢复成原始指针。 */
    public static native void testBreakTables();

    public static native int allowed();

    public static native int gate();

    public static native String lastSite();

    public static native String diag();

    public static native int vaultInit();

    public static native int vaultSelfTest();

    public static native int vaultTamper();

    // C4：UUID 金库
    public static native int vaultPutUuid(long hi, long lo);

    public static native int vaultHasUuid(long hi, long lo);

    public static native int vaultForgetUuid(long hi, long lo);

    public static native int vaultUuidCount();

    public static native int vaultUuidTamper();

    public static native int vaultUuidSelfTest();

    public static native int jvmtiProbe();
}
