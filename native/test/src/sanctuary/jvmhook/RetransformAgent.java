package sanctuary.jvmhook;

import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.io.InputStream;
import a_silly_cat.golems_arsenal.guard.GuardProbe;
import sanctuary.agent.GuardRuntime;
import sanctuary.agent.NativeLoader;

/**
 * 验证 C1/C2：
 *
 * <ul>
 *   <li><b>C1 按目标类过滤</b>：普通类的 retransform 必须<b>照常成功</b>（不再一刀切拒绝）；</li>
 *   <li><b>C1 覆盖守卫类</b>：`a_silly_cat/golems_arsenal/**` 的 retransform / redefine 被拒；</li>
 *   <li><b>C2 静默拒绝</b>：拒绝时不抛异常（旧策略返回 JVMTI_ERROR_NOT_AVAILABLE，
 *       调用方会吃到 java.lang.InternalError）。</li>
 * </ul>
 *
 * <p>跑在普通 JVM（`-javaagent`），不需要 Minecraft。</p>
 */
public final class RetransformAgent {

    private static int failures;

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

        byte[] guardBytes = guardBytes();
        System.out.println("[agent] guard bytes=" + (guardBytes == null ? "null" : guardBytes.length));

        // 1) C1：非守卫类必须照常转发
        int normalBefore = NativeLoader.jvmtiBlocked();
        retransform(inst, RetransformTarget.class, "normal-class");
        check("normal retransform 未被拦",
                NativeLoader.jvmtiBlocked() == normalBefore,
                "blocked=" + NativeLoader.jvmtiBlocked());

        // 2) C1+C2：守卫类 retransform 必须"成功返回但不生效"，且计数 +1
        GuardRuntime.allowJvmti = false;
        int guardBefore = NativeLoader.jvmtiBlocked();
        retransform(inst, GuardProbe.class, "guard-class");
        check("guard retransform 被静默拒绝",
                NativeLoader.jvmtiBlocked() == guardBefore + 1,
                "blocked=" + NativeLoader.jvmtiBlocked());

        // 3) C1：守卫类 redefine 同样被拒
        if (guardBytes != null) {
            try {
                inst.redefineClasses(new ClassDefinition(GuardProbe.class, guardBytes));
                System.out.println("[agent] redefine(guard-class) OK (silent)");
            } catch (Throwable t) {
                System.out.println("[agent] redefine(guard-class) THREW " + t.getClass().getName());
            }
            check("guard redefine 被静默拒绝",
                    NativeLoader.jvmtiBlocked() == guardBefore + 2,
                    "blocked=" + NativeLoader.jvmtiBlocked());
        }

        // 4) 放行策略（trusted）下，守卫类应恢复可改
        GuardRuntime.allowJvmti = true;
        int allowedBefore = NativeLoader.jvmtiBlocked();
        retransform(inst, GuardProbe.class, "guard-allowed");
        check("guard retransform 在 trusted 下放行",
                NativeLoader.jvmtiBlocked() == allowedBefore,
                "blocked=" + NativeLoader.jvmtiBlocked());

        System.out.println("[agent] jvmtiBlocked=" + NativeLoader.jvmtiBlocked()
                + " jnitableDenied=" + NativeLoader.blocked()
                + " failures=" + failures);
        System.out.println(failures == 0 ? "AGENT_TEST_OK" : "AGENT_TEST_FAILED");
    }

    private static byte[] guardBytes() {
        try (InputStream in = RetransformAgent.class.getResourceAsStream(
                "/a_silly_cat/golems_arsenal/guard/GuardProbe.class")) {
            return in == null ? null : in.readAllBytes();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void retransform(Instrumentation inst, Class<?> target, String phase) {
        try {
            inst.retransformClasses(target);
            System.out.println("[agent] retransform(" + phase + ") OK (silent)");
        } catch (Throwable t) {
            System.out.println("[agent] retransform(" + phase + ") THREW "
                    + t.getClass().getName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage()));
            if (phase.startsWith("guard")) {
                failures++;
            }
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            System.out.println("  PASS " + name);
        } else {
            failures++;
            System.out.println("  FAIL " + name + "  (" + detail + ")");
        }
    }
}
