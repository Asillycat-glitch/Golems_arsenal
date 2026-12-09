package a_silly_cat.golems_arsenal.defense;

import a_silly_cat.golems_arsenal.guard.HealthLedger;
import a_silly_cat.golems_arsenal.guard.WindowGuard;
import a_silly_cat.golems_arsenal.guard.sanctuary.AgentBootstrap;
import a_silly_cat.golems_arsenal.guard.sanctuary.HurtTrace;
import a_silly_cat.golems_arsenal.guard.sanctuary.SanctuaryScopes;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;

import java.util.UUID;

/**
 * 防御 jar 的实现：{@link DefenseSpi} 的真身（2026-12-10）。
 *
 * <p>只存在于 {@code src/defense}，不会进功能 jar。功能侧通过
 * {@code DefenseApi} 反射装载本类；没有防御 jar 时功能侧全部走 no-op。</p>
 */
public final class DefenseImpl implements DefenseSpi {

    @Override
    public void install() {
        AgentBootstrap.install();
    }

    @Override
    public void runInternal(Runnable action) {
        SanctuaryScopes.runInternal(action);
    }

    @Override
    public boolean windowEnabled() {
        return WindowGuard.enabled();
    }

    @Override
    public long windowLastTrigger(UUID id) {
        return WindowGuard.lastTrigger(id);
    }

    @Override
    public void windowRecordTrigger(UUID id, long tick) {
        WindowGuard.recordTrigger(id, tick);
    }

    @Override
    public void windowReject(Object golem, String message) {
        if (golem instanceof AbstractGolemEntity<?, ?> g) {
            WindowGuard.reject(g, message);
        }
    }

    @Override
    public void noteTimerWrite(Object golem) {
        if (golem instanceof AbstractGolemEntity<?, ?> g) {
            HealthLedger.noteTimerWrite(g);
        }
    }

    @Override
    public void trace(String message) {
        HurtTrace.log(message);
    }
}
