package a_silly_cat.golems_arsenal.guard;

/**
 * 测试用"守卫类"：包名命中 C1 的守卫前缀（{@code a_silly_cat/golems_arsenal/}），
 * 只存在测试 classpath 里，用来验证"守卫类的 retransform / redefine 会被静默拒绝"。
 */
public final class GuardProbe {
    public static int marker = 1;

    private GuardProbe() {
    }
}
