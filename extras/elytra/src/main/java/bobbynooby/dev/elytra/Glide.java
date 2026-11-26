package bobbynooby.dev.elytra;

import bobbynooby.dev.elytra.mixin.FireworkRocketInvoker;
import bobbynooby.dev.elytra.mixin.TeleportWaitAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The elytra nerf: lighter gravity while gliding, which makes the glide slower and floatier over the same distance, a
 * horizontal speed past which a rocket boosting the glider is ended early, and a horizontal speed cap. The client flies
 * with the synced gravity itself, and a rocket that ends early just looks like a shorter one. The server learns the
 * glider's speed a moment after the client flies it, so past the cap it sets the client's speed across the ground back
 * to the cap, a round trip late; see {@link SpeedCap}. A player {@link YoltElytra#exempt} keeps vanilla's elytra.
 */
final class Glide {
    // An attached rocket sits on the player at its own tick, and the player may have moved since
    private static final double ROCKET_REACH = 8.0;
    private static final double SAME = 1e-9;

    // The name TinyMod logs this mod's own lines under
    private static final Logger LOGGER = LoggerFactory.getLogger("YOLT Elytra");
    // The speed cap's correction on its way to each glider, if any
    private static final InFlight<ServerPlayer> CORRECTIONS = new InFlight<>();

    private Glide() {}

    // Every player, one tick. A player whose tick throws is logged and skipped, so the others still glide by the rules
    // and the throw never reaches the server's own tick.
    static void tickAll(Iterable<ServerPlayer> players) {
        for (ServerPlayer player : players) {
            try {
                tick(player);
            } catch (RuntimeException e) {
                // SLF4J takes a trailing Throwable as the exception, not as an argument
                LOGGER.error("Could not run the elytra tick for {}", player.nameAndId().name(), e);
            }
        }
    }

    /**
     * One player, one tick: the gravity modifier comes off when the mod is off, the player is left out or isn't gliding,
     * and otherwise is set, a rocket boosting a glider past the cut-off or the cap is ended early, and a glider past the
     * cap is held to it, by one correction at a time; see {@link InFlight}.
     */
    static void tick(ServerPlayer player) {
        ElytraSettings settings = YoltElytra.settings();
        if (!settings.enabled() || YoltElytra.exempt(player) || !player.isFallFlying()) {
            clear(player);
            return;
        }
        applyGravity(player, settings.glideGravityMultiplier() - 1.0);
        Vec3 movement = player.getKnownMovement();
        boolean pastCap = SpeedCap.past(movement, settings.speedCap());
        if (pastCap || pastCutoff(player)) {
            endRockets(player);
        }
        hold(player, settings, movement);
    }

    // The client accepted a position packet with this id, read on the server thread
    static void accepted(ServerPlayer player, int id) {
        if (id == SpeedCap.CORRECTION_ID) {
            CORRECTIONS.answered(player);
        }
    }

    /**
     * The server took a move from the client, or a client tick with none. A move past the cap is held at once, not at
     * the end of the tick, so the correction is on its way as soon as it may be. A throw is logged and kept out of the
     * packet handler.
     */
    static void moved(ServerPlayer player) {
        CORRECTIONS.moved(player);
        try {
            if (player.isFallFlying()) {
                ElytraSettings settings = YoltElytra.settings();
                if (settings.enabled() && !YoltElytra.exempt(player)) {
                    hold(player, settings, player.getKnownMovement());
                }
            }
        } catch (RuntimeException e) {
            LOGGER.error("Could not hold {} to the speed cap", player.nameAndId().name(), e);
        }
    }

    // A glider past the cap is sent a correction, unless one is on its way already
    private static void hold(ServerPlayer player, ElytraSettings settings, Vec3 movement) {
        if (((TeleportWaitAccessor) player.connection).yoltElytraAwaitingPositionFromClient() != null) {
            // A teleport sets the client's speed itself, which a correction sent before its accept would undo. The
            // client answers a correction before a teleport sent after it, and every move after the teleport's accept
            // is new.
            CORRECTIONS.forget(player);
            return;
        }
        if (!SpeedCap.past(movement, settings.speedCap())) {
            return;
        }
        // The moves the server has are a round trip behind the client, so one correction at a time: one that landed
        // after the client had slowed would speed it up again
        long tick = player.level().getServer().getTickCount();
        if (CORRECTIONS.maySend(player, tick)) {
            player.connection.send(SpeedCap.correction(SpeedCap.atCap(movement, settings.speedCap())));
            CORRECTIONS.sent(player, tick);
        }
    }

    // True while a rocket fired now would be ended at the glider's next tick: past the cut-off, or past the cap, which
    // ends rockets too, whatever the cut-off is
    static boolean refusesRocket(ServerPlayer player) {
        ElytraSettings settings = YoltElytra.settings();
        if (!settings.enabled() || YoltElytra.exempt(player) || !player.isFallFlying()) {
            return false;
        }
        return pastCutoff(player) || SpeedCap.past(player.getKnownMovement(), settings.speedCap());
    }

    // True while the player glides faster than the rocket cut-off. A cut-off of 0 never cuts.
    static boolean pastCutoff(ServerPlayer player) {
        ElytraSettings settings = YoltElytra.settings();
        if (!settings.enabled() || YoltElytra.exempt(player) || !player.isFallFlying()) {
            return false;
        }
        double cutoff = settings.rocketCutoffSpeed();
        return cutoff > 0 && speed(player) > cutoff;
    }

    // Horizontal metres per second. A player moves itself, so the server's own delta movement isn't their speed; the
    // move packet handler keeps what the client last moved in one tick instead.
    private static double speed(ServerPlayer player) {
        return SpeedCap.metresPerSecond(player.getKnownMovement());
    }

    private static void applyGravity(ServerPlayer player, double amount) {
        AttributeInstance gravity = player.getAttribute(Attributes.GRAVITY);
        if (gravity == null) {
            return;
        }
        AttributeModifier current = gravity.getModifier(YoltElytra.GRAVITY_MODIFIER);
        if (current != null && Math.abs(current.amount() - amount) < SAME) {
            return;
        }
        gravity.addOrUpdateTransientModifier(new AttributeModifier(YoltElytra.GRAVITY_MODIFIER, amount,
                AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }

    // Runs every tick for every player who isn't gliding, so it costs nothing when there is nothing to take off
    private static void clear(ServerPlayer player) {
        AttributeInstance gravity = player.getAttribute(Attributes.GRAVITY);
        if (gravity != null && gravity.getModifier(YoltElytra.GRAVITY_MODIFIER) != null) {
            gravity.removeModifier(YoltElytra.GRAVITY_MODIFIER);
        }
    }

    // Removed rather than exploded, so the rocket ends without a blast or any damage
    private static void endRockets(ServerPlayer player) {
        for (FireworkRocketEntity rocket : player.level().getEntitiesOfClass(FireworkRocketEntity.class,
                player.getBoundingBox().inflate(ROCKET_REACH), candidate -> boosts(candidate, player))) {
            rocket.discard();
        }
    }

    // An attached rocket's owner is the entity it is stuck to
    private static boolean boosts(FireworkRocketEntity rocket, ServerPlayer player) {
        return ((FireworkRocketInvoker) rocket).yoltElytraIsAttachedToEntity() && rocket.getOwner() == player;
    }
}
