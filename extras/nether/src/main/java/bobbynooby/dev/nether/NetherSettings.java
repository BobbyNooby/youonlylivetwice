package bobbynooby.dev.nether;

/** What the 1:1 Nether is set to: on, every dimension's coordinate scale is 1, so the Nether matches the Overworld. */
public record NetherSettings(boolean enabled) {
    public static final NetherSettings DEFAULTS = new NetherSettings(true);

    /** The line /yolt-nether shows, and /yolt-nether reload after it reads the file. */
    public String describe() {
        return enabled ? "The Nether is 1:1 with the Overworld: no fast travel" : "The 1:1 Nether is off: vanilla's 8:1";
    }

    // What the start-up line says after "on" or "off"
    String summary() {
        return enabled ? "the Nether is 1:1 with the Overworld" : "vanilla's 8:1 Nether";
    }
}
