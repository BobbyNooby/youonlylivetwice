package bobbynooby.dev.hosted;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.nether.NetherSettings;
import bobbynooby.dev.nether.YoltNether;

/**
 * The 1:1 Nether is the YOLT Nether mod, shipped inside YOLT's jar. YOLT hosts it: it reads netherScaleOneToOne from
 * YOLT's own config, live, and follows YOLT's single-player switch. The rule is the world's, so no player is left out.
 */
public final class OneToOneNether {
    // Made once: the mod reads the settings at every portal trip and /execute in
    private static final NetherSettings ON = new NetherSettings(true);
    private static final NetherSettings OFF = new NetherSettings(false);

    private OneToOneNether() {}

    public static void init() {
        YoltNether.hostedBy("You Only Live Twice", () -> Settings.on(c -> c.netherScaleOneToOne) ? ON : OFF,
                player -> false);
    }
}
