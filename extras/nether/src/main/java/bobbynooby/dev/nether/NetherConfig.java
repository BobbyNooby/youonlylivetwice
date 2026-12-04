package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.Key;
import bobbynooby.dev.nether.shared.SettingsFile;

import java.nio.file.Path;
import java.util.List;

/**
 * The config file of the mod on its own, config/yolt-nether.json. How the file is read and written is
 * {@link SettingsFile}'s: key by key, so a bad value only keeps that value as it was.
 */
public final class NetherConfig {
    public static final String FILE = "yolt-nether.json";
    static final String ENABLED = "enabled";
    static final SettingsFile<NetherSettings> FORMAT = new SettingsFile<>(FILE, List.of(
            Key.flag(ENABLED, NetherSettings::enabled)),
            values -> new NetherSettings(values.flag(ENABLED)));

    private NetherConfig() {}

    /** Reads the file, writing it first with the fallback values if it isn't there. */
    public static SettingsFile.Result<NetherSettings> load(Path file, NetherSettings fallback) {
        return FORMAT.load(file, fallback);
    }

    /** The JSON for these settings, every key in the order the file lists them. */
    static String json(NetherSettings settings) {
        return FORMAT.json(settings);
    }
}
