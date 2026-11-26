package bobbynooby.dev.hardcore.client;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Lag for the client tests, which run a server in the client's own process: each position packet reaches the client a
 * set number of client ticks late, in the order it came, as on a connection that far from the server. Every other
 * packet comes at once. Only the client thread writes and reads it.
 */
public final class PositionDelay {
    private record Held(ClientboundPlayerPositionPacket packet, long due) {}

    private static final Deque<Held> HELD = new ArrayDeque<>();
    private static int delay;
    private static long now;
    private static boolean releasing;
    private static boolean registered;

    private PositionDelay() {}

    /** From now on each position packet comes this many ticks late. With 0, those held come at the next tick. */
    public static void set(int ticks) {
        if (!registered) {
            ClientTickEvents.START_CLIENT_TICK.register(PositionDelay::release);
            registered = true;
        }
        delay = ticks;
    }

    /** True when the packet is held back, to come later. One behind a held one waits its turn, so none overtakes. */
    public static boolean hold(ClientboundPlayerPositionPacket packet) {
        if (releasing || (delay == 0 && HELD.isEmpty())) {
            return false;
        }
        HELD.add(new Held(packet, now + delay));
        return true;
    }

    // At the start of each client tick, before the player moves, as a packet read off the network is
    private static void release(Minecraft mc) {
        now++;
        ClientPacketListener listener = mc.getConnection();
        while (!HELD.isEmpty() && (delay == 0 || HELD.peek().due() <= now)) {
            Held held = HELD.poll();
            if (listener == null) {
                continue;
            }
            releasing = true;
            try {
                listener.handleMovePlayer(held.packet());
            } finally {
                releasing = false;
            }
        }
    }
}
