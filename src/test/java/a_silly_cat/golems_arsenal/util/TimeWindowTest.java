package a_silly_cat.golems_arsenal.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TimeWindowTest {

    @Test
    void maxUntilClampsToNowPlusMaxWindow() {
        TimeWindow clamped = new TimeWindow(Long.MAX_VALUE, 20L).clamp(1_000L);

        assertEquals(1_000L + TimeWindow.MAX_WINDOW_TICKS, clamped.until());
    }

    @Test
    void negativeCooldownClampsToMinCooldown() {
        TimeWindow clamped = new TimeWindow(5_000L, -1L).clamp(1_000L);

        assertEquals(1_000L + TimeWindow.MIN_COOLDOWN_TICKS, clamped.until());
        assertEquals(TimeWindow.MIN_COOLDOWN_TICKS, clamped.cooldown());
    }

    @Test
    void expiredUntilBecomesZero() {
        TimeWindow clamped = new TimeWindow(999L, 20L).clamp(1_000L);

        assertEquals(0L, clamped.until());
        assertFalse(clamped.scheduled());
    }

    @Test
    void futureUntilStays() {
        TimeWindow clamped = new TimeWindow(5_000L, 20L).clamp(1_000L);

        assertEquals(5_000L, clamped.until());
        assertTrue(clamped.active(1_000L));
    }

    @Test
    void afterSchedulesFromNowUsingCooldown() {
        TimeWindow next = new TimeWindow(0L, 20L).after(1_000L);

        assertEquals(1_020L, next.until());
        assertTrue(next.due(1_020L));
    }
}
