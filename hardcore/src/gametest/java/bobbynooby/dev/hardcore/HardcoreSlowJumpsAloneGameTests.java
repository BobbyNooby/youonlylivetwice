package bobbynooby.dev.hardcore;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Slowed sprint-jumps with no YOLT on the server. A test player has no client, so each test does what the server's move
 * handler does for a real one: the jump, then the move the client says it made, on the ground or not. Each puts back
 * what it changed within its one tick.
 */
public class HardcoreSlowJumpsAloneGameTests {
    private static final BlockPos AT = new BlockPos(1, 1, 1);
    private static final double SLOWED = 0.4;
    // Vanilla's movement speed sprinting, 40% slower: a flat-ground pace of 0.078 x 0.98 / (1 - 0.6 x 0.91) a tick,
    // held to nine tenths of it, and the velocity that leaves the next move at the hold once the client adds its push
    private static final double HOLD = 0.9 * 0.078 * 0.98 / (1.0 - 0.6 * 0.91);
    private static final double HELD_VELOCITY = HOLD - 0.026 * 0.98;
    // A sprint-jump's own move, south, as a client 40% slower makes it
    private static final Vec3 JUMP = new Vec3(0.0, 0.42, 0.4297);
    // A player's base movement speed is a float's 0.1, a little over the double's
    private static final double CLOSE = 1.0E-6;
    // The id of the hold's corrections, which the server never waits for
    private static final int CORRECTION_ID = -1;

    // A player in the game, with a slowdown of the test's own on them alone, sprinting or not, whose client has taken
    // the join's teleport
    private record Hopper(ServerPlayer player, Runnable takeOff) {
        void leave() {
            try {
                takeOff.run();
            } finally {
                TestPlayers.leave(player);
            }
        }
    }

    private static Hopper hopper(GameTestHelper helper, String name, GameType mode, double share, boolean sprinting) {
        ServerPlayer player = TestPlayers.join(helper, name, mode, AT);
        UUID id = player.getUUID();
        Runnable takeOff = Slowdowns.registerForTesting("test", other -> other.getUUID().equals(id) ? share : 0.0);
        Slowdowns.refresh(player);
        player.setSprinting(sprinting);
        TestPlayers.acceptTeleport(player);
        return new Hopper(player, takeOff);
    }

    // A slowdown of the test's on the player already, sprinting, with the join's teleport taken
    private static void held(ServerPlayer player) {
        Slowdowns.refresh(player);
        player.setSprinting(true);
        TestPlayers.acceptTeleport(player);
    }

    // As the server's move handler takes a client's move: whether it ended on the ground, and how far it went
    private static void move(ServerPlayer player, boolean onGround, Vec3 movement) {
        player.setOnGround(onGround);
        player.setKnownMovement(movement);
    }

    // The jump's move gets a correction that sets the speed across the ground, the way the player goes, so the next move
    // is the hold. The server only sees a move a while after the client made it, so the next correction waits for the
    // client's answer to this one and a move after it: a move at the hold that came in first gets nothing, the next one
    // at the hold after the answer is held again, one under it is left alone, and landing ends it: neither a move on the
    // ground nor a fast one in the air after it is held. The server's own place and teleports are left alone.
    @GameTest
    public void aSlowedSprintJumpIsHeldThroughTheAir(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "HeldHop", GameType.SURVIVAL, SLOWED, true);
        try {
            ServerPlayer player = hopper.player();
            helper.assertTrue(Math.abs(Slowdowns.applied(player) - SLOWED) < CLOSE, "the slowdown is "
                    + Slowdowns.applied(player));
            Vec3 at = player.position();
            int teleport = TestPlayers.lastTeleport(player);
            int mark = TestPlayers.mark(player);
            player.jumpFromGround();
            move(player, false, JUMP);
            List<ClientboundPlayerPositionPacket> sent = TestPlayers.positionPackets(player, mark);
            helper.assertValueEqual(sent.size(), 1, "position packets after the jump's move");
            ClientboundPlayerPositionPacket correction = sent.getFirst();
            helper.assertValueEqual(correction.id(), CORRECTION_ID, "the correction's id");
            helper.assertValueEqual(EnumSet.copyOf(correction.relatives()), EnumSet.of(Relative.X, Relative.Y,
                    Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y), "what the client keeps");
            helper.assertValueEqual(correction.change().position(), Vec3.ZERO, "the correction's step");
            helper.assertValueEqual(correction.change().yRot(), 0.0F, "the correction's turn");
            helper.assertValueEqual(correction.change().xRot(), 0.0F, "the correction's tilt");
            Vec3 velocity = correction.change().deltaMovement();
            helper.assertTrue(velocity.distanceTo(new Vec3(0.0, 0.0, HELD_VELOCITY)) < CLOSE,
                    "the velocity sent is " + velocity + ", not " + HELD_VELOCITY + " south");

            move(player, false, new Vec3(HOLD * 0.6, 0.25, HOLD * 0.8));
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 1,
                    "position packets after a move at the hold from before the answer");
            TestPlayers.accept(player, CORRECTION_ID);
            move(player, false, new Vec3(HOLD * 0.6, 0.25, HOLD * 0.8));
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 2,
                    "position packets after a move at the hold after the answer");
            TestPlayers.accept(player, CORRECTION_ID);
            move(player, false, new Vec3(0.0, 0.1, HOLD * 0.8));
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 2, "position packets after a move under the hold");
            move(player, true, JUMP.multiply(1.0, 0.0, 1.0));
            move(player, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 2, "position packets after the landing");

            helper.assertValueEqual(player.position(), at, "the player's place on the server");
            helper.assertValueEqual(TestPlayers.lastTeleport(player), teleport, "the server's last teleport");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // Only the accept of this mod's own correction ends its wait: not one of YOLT Elytra's, whose id is
    // Integer.MAX_VALUE, nor one of an id the server doesn't wait for
    @GameTest
    public void anotherAcceptLeavesTheWait(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "OtherHop", GameType.SURVIVAL, SLOWED, true);
        try {
            ServerPlayer player = hopper.player();
            int mark = TestPlayers.mark(player);
            player.jumpFromGround();
            move(player, false, JUMP);
            TestPlayers.accept(player, Integer.MAX_VALUE);
            TestPlayers.accept(player, TestPlayers.lastTeleport(player) + 5);
            move(player, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 1, "position packets after other accepts");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // The client answers a correction before a teleport sent after it, and the server takes no move until the
    // teleport's accept, so every move after that is new: the teleport ends the wait
    @GameTest
    public void aTeleportEndsTheWait(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "MovedHop", GameType.SURVIVAL, SLOWED, true);
        try {
            ServerPlayer player = hopper.player();
            int mark = TestPlayers.mark(player);
            player.jumpFromGround();
            move(player, false, JUMP);
            Vec3 to = player.position().add(0.0, 1.0, 0.0);
            player.teleportTo(helper.getLevel(), to.x, to.y, to.z, Set.of(), 0.0F, 0.0F, true);
            move(player, false, Vec3.ZERO);
            TestPlayers.acceptTeleport(player);
            move(player, false, JUMP);
            List<ClientboundPlayerPositionPacket> sent = TestPlayers.positionPackets(player, mark);
            helper.assertValueEqual(sent.stream().filter(packet -> packet.id() == CORRECTION_ID).count(), 2L,
                    "corrections once the teleport was accepted");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // A player who comes back is a new player, who waits for no answer the one who left was owed
    @GameTest
    public void aRejoinStartsWithNoWait(GameTestHelper helper) {
        GameProfile profile = TestPlayers.profile("BackHop");
        ServerPlayer first = TestPlayers.join(helper, profile, GameType.SURVIVAL, AT);
        Runnable takeOff = Slowdowns.registerForTesting("test", other -> other.getUUID().equals(profile.id()) ? SLOWED : 0.0);
        ServerPlayer again = null;
        try {
            held(first);
            int firstMark = TestPlayers.mark(first);
            first.jumpFromGround();
            move(first, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(first, firstMark).size(), 1, "position packets before leaving");
            TestPlayers.leave(first);
            first = null;
            again = TestPlayers.join(helper, profile, GameType.SURVIVAL, AT);
            held(again);
            int mark = TestPlayers.mark(again);
            again.jumpFromGround();
            move(again, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(again, mark).size(), 1, "position packets after the rejoin");
        } finally {
            try {
                takeOff.run();
            } finally {
                TestPlayers.leave(first);
                TestPlayers.leave(again);
            }
        }
        helper.succeed();
    }

    // A vanilla client answers every correction, but one that never does isn't waited for past two seconds
    @GameTest(maxTicks = 60)
    public void anUnansweredCorrectionIsWaitedForTwoSeconds(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "LimitHop", GameType.SURVIVAL, SLOWED, true);
        Vec3 atHold = new Vec3(0.0, 0.1, HOLD);
        try {
            ServerPlayer player = hopper.player();
            int mark = TestPlayers.mark(player);
            player.jumpFromGround();
            move(player, false, JUMP);
            helper.runAfterDelay(InFlight.LIMIT_TICKS - 2, () -> {
                try {
                    move(player, false, atHold);
                    helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 1,
                            "position packets just before the limit");
                } catch (RuntimeException e) {
                    hopper.leave();
                    throw e;
                }
            });
            helper.runAfterDelay(InFlight.LIMIT_TICKS + 2, () -> {
                try {
                    move(player, false, atHold);
                    helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 2,
                            "position packets just after the limit");
                } finally {
                    hopper.leave();
                }
                helper.succeed();
            });
        } catch (RuntimeException e) {
            hopper.leave();
            throw e;
        }
    }

    // The hold only ever touches a slowed player's sprint-jump: a player with no slowdown, and one who jumps without
    // sprinting, go as vanilla's do
    @GameTest
    public void noHoldWithoutASlowdownOrASprint(GameTestHelper helper) {
        List<Hopper> hoppers = new ArrayList<>();
        try {
            hoppers.add(hopper(helper, "FreeHop", GameType.SURVIVAL, 0.0, true));
            hoppers.add(hopper(helper, "WalkHop", GameType.SURVIVAL, SLOWED, false));
            for (Hopper hopper : hoppers) {
                assertNotHeld(helper, hopper.player(), hopper.player().getPlainTextName());
            }
        } finally {
            hoppers.forEach(Hopper::leave);
        }
        helper.succeed();
    }

    // With hardcore.slow.jumps off, or every slowdown off through a cap of 0, nothing is held
    @GameTest
    public void noHoldWithTheSwitchOffOrNoSlowdowns(GameTestHelper helper) {
        HardcoreFile.Loaded before = YoltHardcore.swapForTesting(HardcoreCommandGameTests.with(c -> c.slow.jumps = false));
        Hopper hopper = null;
        try {
            hopper = hopper(helper, "SwitchHop", GameType.SURVIVAL, SLOWED, true);
            assertNotHeld(helper, hopper.player(), "with the switch off");
            YoltHardcore.swapForTesting(HardcoreCommandGameTests.with(c -> c.slow.cap = 0.0));
            Slowdowns.refresh(hopper.player());
            helper.assertValueEqual(Slowdowns.applied(hopper.player()), 0.0, "the slowdown under a cap of 0");
            assertNotHeld(helper, hopper.player(), "with a cap of 0");
        } finally {
            try {
                if (hopper != null) {
                    hopper.leave();
                }
            } finally {
                YoltHardcore.swapForTesting(before);
            }
        }
        helper.succeed();
    }

    // A creative player plays outside the hardcore rules, even with a slowdown still on them
    @GameTest
    public void noHoldOutsideTheRules(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "FreeCreative", GameType.CREATIVE, SLOWED, true);
        try {
            helper.assertTrue(Slowdowns.applied(hopper.player()) > 0.0, "no slowdown on the creative player");
            assertNotHeld(helper, hopper.player(), "in creative");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // The air push is the glide's or the hit's from then on, so starting a glide or being hurt mid-jump ends the hold for
    // the rest of that jump
    @GameTest
    public void aGlideOrAHitEndsTheHold(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "EndedHop", GameType.SURVIVAL, SLOWED, true);
        try {
            ServerPlayer player = hopper.player();
            int mark = TestPlayers.mark(player);
            player.jumpFromGround();
            player.startFallFlying();
            move(player, false, JUMP);
            player.stopFallFlying();
            move(player, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 0, "position packets after a glide");

            move(player, true, Vec3.ZERO);
            player.jumpFromGround();
            player.hurtTime = 10;
            move(player, false, JUMP);
            player.hurtTime = 0;
            move(player, false, JUMP);
            helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 0, "position packets after a hit");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // A teleport sets the client's speed itself, so nothing is held while its accept is on the way. The jump isn't over,
    // so the hold goes on once it is in.
    @GameTest
    public void noHoldWhileATeleportWaits(GameTestHelper helper) {
        Hopper hopper = hopper(helper, "WaitHop", GameType.SURVIVAL, SLOWED, true);
        try {
            ServerPlayer player = hopper.player();
            player.jumpFromGround();
            int mark = TestPlayers.mark(player);
            Vec3 to = player.position().add(0.0, 1.0, 0.0);
            player.teleportTo(helper.getLevel(), to.x, to.y, to.z, Set.of(), 0.0F, 0.0F, true);
            move(player, false, JUMP);
            List<ClientboundPlayerPositionPacket> sent = TestPlayers.positionPackets(player, mark);
            helper.assertValueEqual(sent.size(), 1, "position packets while the teleport waits");
            helper.assertTrue(sent.getFirst().id() != CORRECTION_ID, "the one packet sent while the teleport waits is a correction");
            TestPlayers.acceptTeleport(player);
            move(player, false, JUMP);
            sent = TestPlayers.positionPackets(player, mark);
            helper.assertValueEqual(sent.size(), 2, "position packets once the teleport is in");
            helper.assertValueEqual(sent.getLast().id(), CORRECTION_ID, "the id of the packet after the teleport");
        } finally {
            hopper.leave();
        }
        helper.succeed();
    }

    // A sprint-jump and its fast move send nothing
    private static void assertNotHeld(GameTestHelper helper, ServerPlayer player, String when) {
        int mark = TestPlayers.mark(player);
        move(player, true, Vec3.ZERO);
        player.jumpFromGround();
        move(player, false, JUMP);
        move(player, false, JUMP);
        helper.assertValueEqual(TestPlayers.positionPackets(player, mark).size(), 0, "position packets " + when);
    }
}
