package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.TinyMod;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The shared TinyMod, through this mod's copy of it, on a mod of its own so the real one is never hosted here
class TinyModTest {
    private static final NetherSettings FIRST = new NetherSettings(true);
    private static final NetherSettings SECOND = new NetherSettings(false);

    // A second host would silently take over from the first, which still thinks it sets the mod, so it is refused and
    // the first stays
    @Test
    void aSecondHostIsRefusedAndTheFirstStays() {
        TinyMod<NetherSettings> mod = new TinyMod<>(YoltNether.MOD_ID, "YOLT Nether", NetherConfig.FORMAT,
                NetherSettings.DEFAULTS, NetherSettings::enabled, NetherSettings::summary, NetherSettings::describe);
        mod.hostedBy("First Host", () -> FIRST, player -> false);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> mod.hostedBy("Second Host", () -> SECOND, player -> true));
        assertEquals("YOLT Nether is hosted by First Host already, so Second Host can't host it too", thrown.getMessage());
        assertTrue(mod.hosted());
        assertSame(FIRST, mod.settings());
        assertEquals("the settings come from First Host", mod.reload().notes().getFirst());
    }
}
