package bobbynooby.dev.nether;

/**
 * For the mod's client tests, which sit in a package of their own: what they swap of the mod that only this package can
 * reach. Each call is made on the server thread, from a runOnServer or computeOnServer.
 */
public final class ClientBridge {
    private ClientBridge() {}

    /**
     * Puts these settings in use, and returns what puts back the settings in use before. A server start reads the file
     * again, so a test swaps after its server is up and puts back before it stops.
     */
    public static Runnable use(NetherSettings settings) {
        NetherSettings before = YoltNether.swapForTesting(settings);
        return () -> YoltNether.swapForTesting(before);
    }
}
