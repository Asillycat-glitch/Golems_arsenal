package a_silly_cat.golems_arsenal.defense;

import java.util.UUID;

/**
 * 功能侧对防御侧的**唯一**接口（2026-12-10）。
 *
 * <p>方向：功能 → 防御。防御侧实现本接口（在独立的防御 jar 里），
 * 由 {@link DefenseApi} 通过反射装载；没有防御 jar 时全部退化为 no-op。</p>
 *
 * <p>为什么要有它：功能代码里有几处“主动通知防御”的调用（声明内部写、光柱窗口、
 * 计时器写入、追踪日志、agent 安装）。把这 5 类收敛到这张表之后，
 * 功能 jar 不再引用任何 {@code guard} 包里的类，防御可以完全拆出去。</p>
 */
public interface DefenseSpi {

    /** 安装 agent（原来的 AgentBootstrap.install）。 */
    void install();

    /** 声明一段“我们自己的写”，写入口应当放行。 */
    void runInternal(Runnable action);

    /** 光柱窗口守卫是否启用。 */
    boolean windowEnabled();

    /** 上一次光柱触发时间（0 = 从未）。 */
    long windowLastTrigger(UUID id);

    /** 记录一次光柱触发。 */
    void windowRecordTrigger(UUID id, long tick);

    /** 光柱窗口异常：记录并纠正。 */
    void windowReject(Object golem, String message);

    /** 账本：记录一次计时器写入（非伤害）。 */
    void noteTimerWrite(Object golem);

    /** 伤害链路追踪日志（hurt_trace）。 */
    void trace(String message);
}
