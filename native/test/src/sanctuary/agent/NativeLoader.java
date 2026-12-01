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

    public static native int allowed();

    public static native int gate();

    public static native String lastSite();

    public static native String diag();

    public static native int vaultInit();

    public static native int vaultSelfTest();

    public static native int vaultTamper();

    public static native int jvmtiProbe();
}
