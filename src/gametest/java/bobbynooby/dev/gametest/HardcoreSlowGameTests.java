package bobbynooby.dev.gametest;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.core.Yolt;
import bobbynooby.dev.hardcore.Hardcore;
import bobbynooby.dev.hardcore.HardcoreConfig;
import bobbynooby.dev.hardcore.Slowdowns;
import bobbynooby.dev.hardcore.Status;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToDoubleFunction;

// Tests share one server, so each test part slows its own player and no one else
public class HardcoreSlowGameTests {
    private static final BlockPos AT = new BlockPos(1, 1, 1);
    private static final Identifier SLOW = Yolt.id("hardcore_slow");

    // One part that throws must not leave the player without the slowdowns of the others
    @GameTest
    public void slow2AThrowingPartLeavesTheOthers(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "SlowedTwice", GameType.SURVIVAL, AT);
        UUID id = player.getUUID();
        Runnable unregister = Slowdowns.registerForTesting("test", only(id, 0.5));
        Runnable unregisterBroken = Slowdowns.registerForTesting("broken", other -> {
            if (other.getUUID().equals(id)) {
                throw new IllegalStateException("a slowdown part that fails");
            }
            return 0.0;
        });
        boolean waiting = false;
        try {
            helper.runAfterDelay(2, () -> {
                try {
                    helper.assertTrue(Math.abs(Slowdowns.applied(player) - 0.5) < 1e-6,
                            "the slowdown applied is " + Slowdowns.applied(player) + ", not the working part's 0.5");
                } finally {
                    unregisterBroken.run();
                    unregister.run();
                    TestPlayers.leave(player);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                unregisterBroken.run();
                unregister.run();
                TestPlayers.leave(player);
            }
        }
    }

    @GameTest
    public void slow2SlownessPotionStacksOnTop(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "Slowed", GameType.SURVIVAL, AT);
        Runnable unregister = Slowdowns.registerForTesting("test", only(player.getUUID(), 0.5));
        boolean waiting = false;
        try {
            player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 1200, 1));
            helper.runAfterDelay(2, () -> {
                try {
                    AttributeInstance speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
                    helper.assertTrue(speed != null, "no movement speed");
                    double expected = speed.getBaseValue() * 0.5 * 0.7;
                    helper.assertTrue(Math.abs(speed.getValue() - expected) < 1e-6,
                            "movement speed " + speed.getValue() + ", not " + expected);
                    long ours = speed.getModifiers().stream().filter(modifier -> modifier.is(SLOW)).count();
                    helper.assertValueEqual(ours, 1L, "YOLT slow modifiers");
                } finally {
                    unregister.run();
                    TestPlayers.leave(player);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                unregister.run();
                TestPlayers.leave(player);
            }
        }
    }

    // Each check comes straight after the step, with no tick in between, so it is the join or respawn hook that put the
    // modifier back
    @GameTest
    public void slow3ComesBackAfterRelogAndRespawn(GameTestHelper helper) {
        ServerPlayer[] current = {TestPlayers.join(helper, "Relogger", GameType.SURVIVAL, AT)};
        GameProfile profile = current[0].getGameProfile();
        Runnable unregister = Slowdowns.registerForTesting("test", only(profile.id(), 0.2));
        boolean waiting = false;
        try {
            helper.runAfterDelay(2, () -> {
                try {
                    assertSlow(helper, current[0], 0.2, "after the join");
                    TestPlayers.leave(current[0]);
                    current[0] = null;
                    current[0] = TestPlayers.rejoin(helper, profile, GameType.SURVIVAL, AT);
                    assertSlow(helper, current[0], 0.2, "after the relog");
                    GraveDeathGameTests.respawnBesideTest(helper, current[0]);
                    current[0] = TestPlayers.respawn(current[0], false, Entity.RemovalReason.KILLED);
                    assertSlow(helper, current[0], 0.2, "after a death's respawn");
                    current[0] = TestPlayers.respawn(current[0], true, Entity.RemovalReason.CHANGED_DIMENSION);
                    assertSlow(helper, current[0], 0.2, "after the way back from the End");
                } finally {
                    unregister.run();
                    if (current[0] != null) {
                        TestPlayers.leave(current[0]);
                    }
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                unregister.run();
                TestPlayers.leave(current[0]);
            }
        }
    }

    @GameTest
    public void slow4CreativeAndSpectatorGetNone(GameTestHelper helper) {
        ServerPlayer creative = TestPlayers.join(helper, "Builder", GameType.CREATIVE, AT);
        ServerPlayer spectator = TestPlayers.join(helper, "Watcher", GameType.SPECTATOR, AT);
        Set<UUID> ids = Set.of(creative.getUUID(), spectator.getUUID());
        Runnable unregister = Slowdowns.registerForTesting("test", player -> ids.contains(player.getUUID()) ? 0.5 : 0.0);
        // Once only: a failed first step cleans up, and the second step may still run after it
        AtomicBoolean cleaned = new AtomicBoolean();
        Runnable cleanUp = () -> {
            if (cleaned.compareAndSet(false, true)) {
                unregister.run();
                TestPlayers.leave(creative);
                TestPlayers.leave(spectator);
            }
        };
        boolean waiting = false;
        try {
            // Both steps are set up here, since one added while the test runs its steps could be skipped
            helper.runAfterDelay(2, () -> {
                try {
                    assertSlow(helper, creative, 0.0, "in creative");
                    assertSlow(helper, spectator, 0.0, "in spectator");
                    creative.setGameMode(GameType.SURVIVAL);
                    spectator.setGameMode(GameType.SURVIVAL);
                } catch (RuntimeException e) {
                    cleanUp.run();
                    throw e;
                }
            });
            helper.runAfterDelay(4, () -> {
                try {
                    assertSlow(helper, creative, 0.5, "two ticks after creative went survival");
                    assertSlow(helper, spectator, 0.5, "two ticks after spectator went survival");
                } finally {
                    cleanUp.run();
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                cleanUp.run();
            }
        }
    }

    @GameTest(maxTicks = 60)
    public void off1NoModifiersWithTheLayerOff(GameTestHelper helper) {
        helper.assertFalse(Hardcore.anyOn(), "a hardcore switch is on");
        ServerPlayer player = TestPlayers.join(helper, "Plain", GameType.SURVIVAL, AT);
        boolean waiting = false;
        try {
            helper.runAfterDelay(40, () -> {
                try {
                    for (Holder<Attribute> attribute : BuiltInRegistries.ATTRIBUTE.listElements().toList()) {
                        AttributeInstance instance = player.getAttribute(attribute);
                        if (instance == null) {
                            continue;
                        }
                        for (AttributeModifier modifier : instance.getModifiers()) {
                            helper.assertFalse(Ours.is(modifier.id()),
                                    "modifier " + modifier.id() + " on " + attribute.getRegisteredName());
                        }
                    }
                } finally {
                    TestPlayers.leave(player);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                TestPlayers.leave(player);
            }
        }
    }

    // A part that comes out as NaN counts as nothing, so the others still slow the player and the report's total is
    // theirs. Weight goes on for the report only, within the tick, so it has a layer to report on.
    @GameTest
    public void slow2ANaNPartLeavesTheOthers(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "SlowedNaN", GameType.SURVIVAL, AT);
        UUID id = player.getUUID();
        Runnable unregister = Slowdowns.registerForTesting("test", only(id, 0.2));
        Runnable unregisterNaN = Slowdowns.registerForTesting("nan", only(id, Double.NaN));
        Runnable cleanUp = BodyTestKit.once(() -> {
            unregisterNaN.run();
            unregister.run();
            TestPlayers.leave(player);
        });
        boolean waiting = false;
        try {
            helper.runAfterDelay(2, () -> {
                HardcoreConfig.WeightSection weight = Settings.get().hardcore.weight;
                boolean weightBefore = weight.enabled;
                try {
                    assertSlow(helper, player, 0.2, "with a NaN part beside a part of 0.2");
                    weight.enabled = true;
                    List<String> report = Status.report(player).stream().map(Component::getString).toList();
                    helper.assertTrue(report.contains("Total 20% slower · cap 50%"), "the report: " + report);
                } finally {
                    weight.enabled = weightBefore;
                    cleanUp.run();
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                cleanUp.run();
            }
        }
    }

    // Hosted, the switch is YOLT's hardcore.slow.jumps. A test player has no client, so the test does what the move
    // handler does for a real one: the jump, then the jump's move. With the switch on the move gets one correction that
    // sets the speed across the ground, the way the player goes, to nine tenths of their running pace less one air push;
    // with it off, none.
    @GameTest
    public void slow2ASlowedSprintJumpIsHeldThroughTheAir(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "SlowedHop", GameType.SURVIVAL, AT);
        Runnable unregister = Slowdowns.registerForTesting("test", only(player.getUUID(), 0.4));
        HardcoreConfig.SlowSection slow = Settings.get().hardcore.slow;
        boolean jumpsBefore = slow.jumps;
        Runnable cleanUp = BodyTestKit.once(() -> {
            slow.jumps = jumpsBefore;
            unregister.run();
            TestPlayers.leave(player);
        });
        boolean waiting = false;
        try {
            OffsetTestKit.settle(helper, player);
            helper.runAfterDelay(2, () -> {
                try {
                    assertSlow(helper, player, 0.4, "before the jump");
                    player.setSprinting(true);
                    // 0.1 x 1.3 x 0.6 sprinting 40% slower: 0.9 of its flat-ground pace, less the client's air push
                    double held = 0.9 * 0.078 * 0.98 / (1.0 - 0.6 * 0.91) - 0.026 * 0.98;
                    int mark = OffsetTestKit.mark(player);
                    jump(player);
                    List<ClientboundPlayerPositionPacket> sent = OffsetTestKit.sent(player, mark,
                            ClientboundPlayerPositionPacket.class);
                    helper.assertValueEqual(sent.size(), 1, "position packets after a slowed sprint-jump");
                    helper.assertValueEqual(sent.getFirst().id(), -1, "the correction's id");
                    helper.assertValueEqual(sent.getFirst().change().position(), Vec3.ZERO, "the correction's step");
                    Vec3 velocity = sent.getFirst().change().deltaMovement();
                    helper.assertTrue(velocity.distanceTo(new Vec3(0.0, 0.0, held)) < 1e-6,
                            "the velocity sent is " + velocity + ", not " + held + " south");

                    // Answered, as a client answers it, so only the switch can keep the next jump from a correction
                    TestPlayers.receive(player, new ServerboundAcceptTeleportationPacket(-1, player.getX(), player.getY(),
                            player.getZ(), player.getYRot(), player.getXRot()));
                    slow.jumps = false;
                    mark = OffsetTestKit.mark(player);
                    jump(player);
                    helper.assertValueEqual(OffsetTestKit.sent(player, mark, ClientboundPlayerPositionPacket.class).size(), 0,
                            "position packets with hardcore.slow.jumps off");
                } finally {
                    cleanUp.run();
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                cleanUp.run();
            }
        }
    }

    // From the ground, as the move handler takes a client's sprint-jump south
    private static void jump(ServerPlayer player) {
        player.setOnGround(true);
        player.setKnownMovement(Vec3.ZERO);
        player.jumpFromGround();
        player.setOnGround(false);
        player.setKnownMovement(new Vec3(0.0, 0.42, 0.4297));
    }

    private static ToDoubleFunction<ServerPlayer> only(UUID id, double share) {
        return player -> player.getUUID().equals(id) ? share : 0.0;
    }

    // The amount the YOLT modifier takes off, 0 for none
    private static void assertSlow(GameTestHelper helper, ServerPlayer player, double expected, String when) {
        AttributeInstance speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        helper.assertTrue(speed != null, "no movement speed " + when);
        AttributeModifier modifier = speed.getModifier(SLOW);
        double amount = modifier == null ? 0.0 : modifier.amount();
        helper.assertTrue(Math.abs(amount + expected) < 1e-9, "slow modifier " + amount + " " + when + ", not " + -expected);
        if (modifier != null) {
            helper.assertTrue(modifier.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL,
                    "slow modifier operation " + modifier.operation() + " " + when);
        }
    }
}
