package sanctuary.agent;

/**
 * 测试桩（native/test 专用）：DLL 里的 {@code bind_java} 会 FindClass
 * {@code sanctuary/agent/GuardRuntime}，并取两个静态方法：
 * <ul>
 *   <li>{@code nativeFieldWrite(Object, String)Z} —— JNI 字段写门</li>
 *   <li>{@code nativeJvmtiAllowed(String)Z} —— JVMTI 表门</li>
 * </ul>
 *
 * <p>JNI 只按"类名 + 方法名 + 签名"绑定，所以这里只要签名一致，就能在
 * 没有 Minecraft、没有 agent 的普通 JVM 里把整条链路跑起来。</p>
 *
 * <p><b>这里不是真实策略</b>：{@link #allow} 由测试脚本显式翻转，用来断言
 * "允许 → 写生效 / 拒绝 → 写被丢弃"。</p>
 */
public final class GuardRuntime {

    /** true = 允许 JNI 字段写；false = 丢弃。 */
    public static volatile boolean allow = false;

    /** true = JVMTI 表门放行（agent 测试用来对比"拒/放"两种结果）。 */
    public static volatile boolean allowJvmti = false;

    /** 被问了多少次。 */
    public static volatile int asked;

    /** 最近一次问的 site。 */
    public static volatile String lastSite = "none";

    private GuardRuntime() {
    }

    public static boolean nativeFieldWrite(Object target, String site) {
        asked++;
        lastSite = site;
        return allow;
    }

    public static boolean nativeJvmtiAllowed(String op) {
        // 测试不主动调 JVMTI 操作；表门装没装上由 DLL 的 gate() 单独断言。
        // agent 测试会把它翻成 true，用来对比"拒绝 vs 放行"。
        return allowJvmti;
    }
}
