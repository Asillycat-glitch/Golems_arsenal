package a_silly_cat.golems_arsenal.guard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthAuditMathTest {

    @Test
    void absorptionReducesActualLoss() {
        assertEquals(6.0F, HealthAuditMath.absorbedLoss(10.0F, 4.0F), 0.0001F);
    }

    @Test
    void fullAbsorptionMeansNoLoss() {
        assertEquals(0.0F, HealthAuditMath.absorbedLoss(10.0F, 20.0F), 0.0001F);
    }

    @Test
    void invalidAmountsProduceNoLoss() {
        assertEquals(0.0F, HealthAuditMath.absorbedLoss(Float.NaN, 0.0F), 0.0001F);
        assertEquals(0.0F, HealthAuditMath.absorbedLoss(-5.0F, 0.0F), 0.0001F);
    }

    @Test
    void expectedAfterDamageUsesAbsorption() {
        assertEquals(94.0F, HealthAuditMath.expectedAfterDamage(100.0F, 10.0F, 4.0F), 0.0001F);
    }

    @Test
    void expectedAfterLethalDamageIsClampedToZero() {
        assertEquals(0.0F, HealthAuditMath.expectedAfterDamage(5.0F, 50.0F, 0.0F), 0.0001F);
    }

    @Test
    void expectedAfterHealIsClampedToMax() {
        assertEquals(100.0F, HealthAuditMath.expectedAfterHeal(90.0F, 100.0F, 30.0F), 0.0001F);
    }

    @Test
    void matchingExpectedIsNotUnexplained() {
        assertFalse(HealthAuditMath.unexplained(94.0F, 94.0F));
    }

    @Test
    void mismatchIsUnexplained() {
        assertTrue(HealthAuditMath.unexplained(94.0F, 90.0F));
    }

    @Test
    void nonFiniteValuesAreNotAudited() {
        assertFalse(HealthAuditMath.unexplained(Float.NaN, 90.0F));
        assertFalse(HealthAuditMath.unexplained(94.0F, Float.NaN));
    }
}
