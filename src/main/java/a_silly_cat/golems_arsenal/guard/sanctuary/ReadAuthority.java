package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.guard.HealthLedger;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;

/**
 * 最高风险层：读侧权威（2026-12-10）。
 *
 * <p>把宿主的血量权威方法 {@code GuardedEntity#getGuardedDataImpl} 覆盖成账本值，
 * 让"直接写 {@code guardedData} 字段"的攻击对结算失效。</p>
 *
 * <p><b>前置条件</b>（缺一不可，故意做得很苛刻）：</p>
 * <ul>
 *   <li>配置 {@code sanctuary.authority_read = true}；</li>
 *   <li>{@code sanctuary.mode = ENFORCE}；</li>
 *   <li>{@code sanctuary.hard_lock = true}（否则没有每 tick 兜底）；</li>
 *   <li>agent 已附加、native 已安装、字段门至少成功套过一次（{@link AgentBridge#agentReady()}）。</li>
 * </ul>
 *
 * <p>任何一条不满足就返回 false，读侧保持宿主原值——不会出现"只有这一层在扛"的状态。</p>
 */
public final class ReadAuthority {

    private static volatile Boolean cachedActive;

    private ReadAuthority() {
    }

    public static boolean active() {
        Boolean cached = cachedActive;
        if (cached != null) {
            return cached;
        }
        boolean value = compute();
        cachedActive = value;
        return value;
    }

    /** 配置热重载时调用（/ga guard reload 或 config 事件）。 */
    public static void invalidate() {
        cachedActive = null;
    }

    private static boolean compute() {
        try {
            if (!a_silly_cat.golems_arsenal.Config.SANCTUARY_AUTHORITY_READ.get()) {
                return false;
            }
            if (Sanctuary.mode() != SanctuaryMode.ENFORCE) {
                return false;
            }
            if (!a_silly_cat.golems_arsenal.Config.SANCTUARY_HARD_LOCK.get()) {
                return false;
            }
            return AgentBridge.agentReady();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 受保护且账本在跟踪时，返回账本值；否则返回 null（调用方保持原值）。 */
    public static Float ledgerValue(Object entity) {
        try {
            if (!(entity instanceof AbstractGolemEntity<?, ?> golem)) {
                return null;
            }
            if (!Sanctuary.protectedGolem(golem)) {
                return null;
            }
            if (!HealthLedger.tracked(golem)) {
                return null;
            }
            float expected = HealthLedger.expectedOf(golem);
            return Float.isFinite(expected) ? expected : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
