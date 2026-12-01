package sanctuary.jvmhook;

import java.lang.instrument.Instrumentation;
import sanctuary.agent.GuardRuntime;
import sanctuary.agent.NativeLoader;

/**
 * 回答一个问题：**表门拒绝第三方 retransform 时，调用方到底看到什么？**
 *
 * <p>流程（普通 JVM，`-javaagent` 启动，无 Minecraft）：</p>
 * <ol>
 *   <li>{@code premain} 拿到真正的 {@link Instrumentation}；</li>
 *   <li>加载并安装我们的 DLL（表门装好，默认策略 = 拒绝）；</li>
 *   <li>调一次 {@code retransformClasses} → 观察抛什么/是否静默；</li>
 *   <li>把测试桩的策略翻成"允许"，再调一次 → 应当成功。</li>
 * </ol>
 *
 * <p>这样"会不会炸别人"就不是猜的：异常类型是实测输出。</p>
 */
public final class RetransformAgent {

    private RetransformAgent() {
    }

    public static void premain(String args, Instrumentation inst) {
        String dll = System.getProperty("sanctuary.test.dll");
        System.out.println("[agent] dll=" + dll
                + " retransformSupported=" + inst.isRetransformClassesSupported());
        try {
            System.load(dll);
            int code = NativeLoader.install();
            System.out.println("[agent] install=" + code + " gate=" + NativeLoader.gate());
        } catch (Throwable t) {
            System.out.println("[agent] install FAILED: " + t);
            return;
        }
        attempt(inst, "deny");
        GuardRuntime.allowJvmti = true;
        attempt(inst, "allow");
    }

    private static void attempt(Instrumentation inst, String phase) {
        try {
            inst.retransformClasses(RetransformTarget.class);
            System.out.println("[agent] retransform(" + phase + ") OK");
        } catch (Throwable t) {
            System.out.println("[agent] retransform(" + phase + ") THREW "
                    + t.getClass().getName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage()));
        }
    }
}
