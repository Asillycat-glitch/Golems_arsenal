package a_silly_cat.golems_arsenal.guard.sanctuary;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sanctuary 判定表：纯函数，不需要 Minecraft 运行时。
 *
 * <p>锁住四条语义：敌人/环境/内部伤害放行；自己人默认拒绝；操作级伤害不看攻击者；
 * 五个开关各自只影响自己那一类，互不串味。</p>
 */
public class SanctuaryRulesTest {

    @Test
    void enemyInternalAndEnvironmentAlwaysPassUnderDefaultRules() {
        SanctuaryRules rules = SanctuaryRules.DEFAULT;

        assertTrue(rules.allows(SourceKind.ENEMY));
        assertTrue(rules.allows(SourceKind.INTERNAL));
        assertTrue(rules.allows(SourceKind.ENVIRONMENT));
    }

    /**
     * 2026-12-04 起：默认放行"正常伤害"（含主人/友军），只拒操作级与来路不明。
     * 判定标准是"机制"：正常伤害可以击杀傀儡，清除类不行。
     */
    @Test
    void normalDamagePassesByDefaultAndOnlyOperationIsDenied() {
        SanctuaryRules rules = SanctuaryRules.DEFAULT;

        assertTrue(rules.allows(SourceKind.OWNER));
        assertTrue(rules.allows(SourceKind.OWNER_PROJECTILE));
        assertTrue(rules.allows(SourceKind.ALLY));
        assertFalse(rules.allows(SourceKind.UNATTRIBUTED));
        assertFalse(rules.allows(SourceKind.OPERATION));
    }

    @Test
    void operationIsDeniedEvenWhenEveryIdentitySwitchIsOff() {
        // “操作级”不看攻击者：把 owner/ally/unattributed 全关掉，它仍然被拒。
        SanctuaryRules rules = new SanctuaryRules(false, false, false, true, true);

        assertTrue(rules.allows(SourceKind.OWNER));
        assertTrue(rules.allows(SourceKind.ALLY));
        assertTrue(rules.allows(SourceKind.UNATTRIBUTED));
        assertFalse(rules.allows(SourceKind.OPERATION));
    }

    @Test
    void operationCanBeTurnedOffWithoutTouchingEnemy() {
        SanctuaryRules rules = new SanctuaryRules(true, true, true, true, false);

        assertTrue(rules.allows(SourceKind.OPERATION));
        assertTrue(rules.allows(SourceKind.ENEMY));
        assertFalse(rules.allows(SourceKind.OWNER));
    }

    @Test
    void ownerSwitchDoesNotAffectAllyOrUnattributed() {
        SanctuaryRules rules = new SanctuaryRules(false, true, true, true, true);

        assertTrue(rules.allows(SourceKind.OWNER));
        assertTrue(rules.allows(SourceKind.OWNER_PROJECTILE));
        assertFalse(rules.allows(SourceKind.ALLY));
        assertFalse(rules.allows(SourceKind.UNATTRIBUTED));
    }

    @Test
    void allySwitchDoesNotAffectOwner() {
        SanctuaryRules rules = new SanctuaryRules(true, false, true, true, true);

        assertTrue(rules.allows(SourceKind.ALLY));
        assertFalse(rules.allows(SourceKind.OWNER));
    }

    @Test
    void unattributedSwitchDoesNotAffectOwnerOrEnvironment() {
        SanctuaryRules rules = new SanctuaryRules(true, true, false, true, true);

        assertTrue(rules.allows(SourceKind.UNATTRIBUTED));
        assertFalse(rules.allows(SourceKind.OWNER));
        assertTrue(rules.allows(SourceKind.ENVIRONMENT));
    }

    @Test
    void environmentCanBeTurnedOffWithoutTouchingEnemy() {
        SanctuaryRules rules = new SanctuaryRules(true, true, true, false, true);

        assertFalse(rules.allows(SourceKind.ENVIRONMENT));
        assertTrue(rules.allows(SourceKind.ENEMY));
    }

    @Test
    void allIdentitySwitchOffStillOnlyDeniesOperation() {
        SanctuaryRules rules = new SanctuaryRules(false, false, false, true, true);

        assertTrue(rules.allows(SourceKind.OWNER));
        assertTrue(rules.allows(SourceKind.OWNER_PROJECTILE));
        assertTrue(rules.allows(SourceKind.ALLY));
        assertTrue(rules.allows(SourceKind.UNATTRIBUTED));
        assertTrue(rules.allows(SourceKind.ENEMY));
        assertTrue(rules.allows(SourceKind.INTERNAL));
        assertTrue(rules.allows(SourceKind.ENVIRONMENT));
        assertFalse(rules.allows(SourceKind.OPERATION));
    }
}
