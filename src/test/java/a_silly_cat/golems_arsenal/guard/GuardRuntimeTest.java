package a_silly_cat.golems_arsenal.guard;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class GuardRuntimeTest {

    private static final List<String> BLACKLIST = List.of("fantasy_ending", "arcanevortex");

    @Test
    void unloadedConfigStaysOff() {
        GuardRuntime.GuardState state = GuardRuntime.evaluate(false, true, BLACKLIST, id -> true);

        assertEquals(GuardMode.OFF, state.mode());
        assertFalse(state.configLoaded());
        assertTrue(state.detectedMods().isEmpty());
    }

    @Test
    void loadedConfigWithNoLoadedModsStaysOff() {
        GuardRuntime.GuardState state = GuardRuntime.evaluate(true, true, BLACKLIST, id -> false);

        assertEquals(GuardMode.OFF, state.mode());
        assertTrue(state.configLoaded());
        assertTrue(state.detectedMods().isEmpty());
    }

    @Test
    void loadedBlacklistHitStartsShadowAndRecordsMod() {
        GuardRuntime.GuardState state = GuardRuntime.evaluate(true, true, BLACKLIST,
                id -> id.equals("fantasy_ending"));

        assertEquals(GuardMode.SHADOW, state.mode());
        assertEquals(Set.of("fantasy_ending"), state.detectedMods());
        assertTrue(state.configLoaded());
    }

    @Test
    void autoDisabledStaysOff() {
        GuardRuntime.GuardState state = GuardRuntime.evaluate(true, false, BLACKLIST, id -> true);

        assertEquals(GuardMode.OFF, state.mode());
        assertTrue(state.detectedMods().isEmpty());
    }

    @Test
    void detectedOrderIsSorted() {
        GuardRuntime.GuardState state = GuardRuntime.evaluate(true, true,
                List.of("zmod", "amod", "mmod"), id -> true);

        assertEquals(List.of("amod", "mmod", "zmod"), List.copyOf(state.detectedMods()));
    }

    @Test
    void reloadCanTurnShadowOffAgain() {
        GuardRuntime.GuardState before = GuardRuntime.evaluate(true, true, BLACKLIST,
                id -> id.equals("fantasy_ending"));
        GuardRuntime.GuardState after = GuardRuntime.evaluate(true, true, List.of(), id -> true);

        assertEquals(GuardMode.SHADOW, before.mode());
        assertEquals(GuardMode.OFF, after.mode());
        assertTrue(after.detectedMods().isEmpty());
    }
}
