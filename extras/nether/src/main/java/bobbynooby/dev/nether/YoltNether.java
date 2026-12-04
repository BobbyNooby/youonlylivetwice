package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.SettingsFile;
import bobbynooby.dev.nether.shared.TinyMod;
import net.fabricmc.api.ModInitializer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * YOLT Nether: the Nether at the Overworld's scale, so there is no fast travel.
 * <p>
 * On its own, it reads config/yolt-nether.json at each server start and on /yolt-nether reload. A mod that ships it
 * inside its own jar can take over instead: it calls {@link #hostedBy} from its own onInitialize, and from then on the
 * settings come from that mod, the file is never read or written and the command isn't there. Every mod's onInitialize
 * runs before any server starts, so the order the two mods load in doesn't matter. {@link TinyMod} does all of this;
 * the methods here hand it on.
 */
public final class YoltNether implements ModInitializer {
    public static final String MOD_ID = "yolt-nether";
    static final TinyMod<NetherSettings> MOD = new TinyMod<>(MOD_ID, "YOLT Nether", NetherConfig.FORMAT,
            NetherSettings.DEFAULTS, NetherSettings::enabled, NetherSettings::summary, NetherSettings::describe);

    @Override
    public void onInitialize() {
        MOD.init();
    }

    /**
     * Hands this mod's settings to another mod. settings is read at every use, so it can hand out its live config. The
     * rule is the world's, not a player's, so exempt is never asked. Called once, from the host's own onInitialize.
     */
    public static void hostedBy(String name, Supplier<NetherSettings> settings, Predicate<ServerPlayer> exempt) {
        MOD.hostedBy(name, settings, exempt);
    }

    /** The settings in use now. */
    public static NetherSettings settings() {
        return MOD.settings();
    }

    /** True when another mod hands this one its settings. */
    public static boolean hosted() {
        return MOD.hosted();
    }

    /**
     * Reads the file again. A key that is missing or refused keeps the value in use, and a file that can't be read at
     * all changes nothing. While hosted it does nothing, since the host's config is the one in use.
     */
    public static SettingsFile.Result<NetherSettings> reload() {
        return MOD.reload();
    }

    static Path configFile() {
        return MOD.configFile();
    }

    // For the mod's own GameTests: swaps the settings in for one test, which puts them back within the same tick
    static NetherSettings swapForTesting(NetherSettings settings) {
        return MOD.swapForTesting(settings);
    }
}
