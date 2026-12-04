package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.SettingsFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A reload reads the file with the settings in use as the fallback, and a server start with the defaults
class NetherConfigTest {
    private static final NetherSettings OFF = new NetherSettings(false);

    @TempDir
    Path folder;

    private Path file(String text) throws IOException {
        Path file = folder.resolve(NetherConfig.FILE);
        Files.writeString(file, text);
        return file;
    }

    @Test
    void theDefaultsAreOn() {
        assertEquals(new NetherSettings(true), NetherSettings.DEFAULTS);
    }

    @Test
    void aMissingFileIsWrittenOn() throws IOException {
        Path file = folder.resolve("config").resolve(NetherConfig.FILE);
        SettingsFile.Result<NetherSettings> result = NetherConfig.load(file, NetherSettings.DEFAULTS);
        assertFalse(result.failed(), result.notes().toString());
        assertEquals(NetherSettings.DEFAULTS, result.settings());
        assertEquals("{\n  \"enabled\": true\n}\n", Files.readString(file));
    }

    @Test
    void enabledFalseLoadsAsOff() throws IOException {
        SettingsFile.Result<NetherSettings> result = NetherConfig.load(file("{\"enabled\": false}"), NetherSettings.DEFAULTS);
        assertFalse(result.failed(), result.notes().toString());
        assertEquals(OFF, result.settings());
        assertTrue(result.notes().isEmpty(), result.notes().toString());
    }

    // Text is not a flag, so the value in use stays, whichever it is, and the file is left as typed
    @Test
    void textForEnabledKeepsTheValueInUseAndNamesIt() throws IOException {
        String typed = "{\"enabled\": \"yes\"}";
        for (NetherSettings inUse : List.of(NetherSettings.DEFAULTS, OFF)) {
            Path file = file(typed);
            SettingsFile.Result<NetherSettings> result = NetherConfig.load(file, inUse);
            assertFalse(result.failed(), result.notes().toString());
            assertEquals(inUse, result.settings());
            assertEquals(List.of("enabled must be true or false, kept " + inUse.enabled()), result.notes());
            assertEquals(typed, Files.readString(file), "the file was written over");
        }
    }

    @Test
    void aFileThatIsntJsonFailsAndAReloadChangesNothing() throws IOException {
        for (String bad : List.of("{ \"enabled\": ", "enabled: false", "[false]", "")) {
            Path file = file(bad);
            SettingsFile.Result<NetherSettings> result = NetherConfig.load(file, OFF);
            assertTrue(result.failed(), "'" + bad + "' was read");
            assertEquals(OFF, result.settings(), bad);
            assertTrue(result.notes().stream().anyMatch(note -> note.startsWith(NetherConfig.FILE)),
                    bad + ": " + result.notes());
            assertEquals(bad, Files.readString(file), "'" + bad + "' was written over");
        }
    }

    @Test
    void theDescribeLine() {
        assertEquals("The Nether is 1:1 with the Overworld: no fast travel", NetherSettings.DEFAULTS.describe());
        assertEquals("The 1:1 Nether is off: vanilla's 8:1", OFF.describe());
    }
}
