package a_silly_cat.golems_arsenal.guard.combat;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CombatProfilesTest {

    @Test
    void capabilitiesAreAllOrNothing() {
        ItemProfile profile = ItemProfile.of("test",
                Set.of(CombatCapability.NORMAL_MELEE, CombatCapability.CUSTOM_HOOK));

        assertTrue(profile.combat());
        assertFalse(profile.supported());
    }

    @Test
    void plainMeleeProfileIsSupported() {
        ItemProfile profile = ItemProfile.of("test", Set.of(CombatCapability.NORMAL_MELEE));

        assertTrue(profile.combat());
        assertTrue(profile.supported());
    }

    @Test
    void rangedProfileIsSupported() {
        ItemProfile profile = ItemProfile.of("test", Set.of(CombatCapability.NORMAL_RANGED));

        assertTrue(profile.supported());
    }
}
