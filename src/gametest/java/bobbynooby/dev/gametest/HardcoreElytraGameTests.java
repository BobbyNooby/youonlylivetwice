package bobbynooby.dev.gametest;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.coords.CoordinateOffsets;
import bobbynooby.dev.coords.Offset;
import bobbynooby.dev.elytra.YoltElytra;
import bobbynooby.dev.elytra.mixin.FireworkRocketInvoker;
import bobbynooby.dev.elytra.mixin.TeleportWaitAccessor;
import bobbynooby.dev.gametest.mixin.TeleportCountAccessor;
import bobbynooby.dev.hardcore.HardcoreConfig;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// The elytra nerf stays on through each test's environment, which puts it back when the batch ends. Test players are
// never ticked, so a glide is the flag the server sets when one starts, and their speed is the movement the server
// keeps from the client's move packets, set the way the packet handler sets it.
public class HardcoreElytraGameTests {
    private static final String ELYTRA = "you-only-live-twice-gametest:hardcore_elytra";
    // The cut-off and the speed cap at 0, so a batch of its own
    private static final String ELYTRA_CUTOFF_ZERO = "you-only-live-twice-gametest:hardcore_elytra_cutoff_zero";
    // The nerf on, in a batch of its own, since its test turns it off mid-glide
    private static final String ELYTRA_SWITCH = "you-only-live-twice-gametest:hardcore_elytra_switch";
    private static final BlockPos AT = new BlockPos(1, 1, 1);
    private static final double CLOSE = 1e-9;
    // Blocks per tick: 30 m/s and 10 m/s, either side of the 20 m/s cut-off
    private static final double FAST = 1.5;
    private static final double SLOW = 0.5;
    private static final double ROCKET_REACH = 8.0;

    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra1GravityChangesOnlyWhileGliding(GameTestHelper helper) {
        ServerPlayer glider = glider(helper, "GravityGlider", GameType.SURVIVAL, 0.0);
        ServerPlayer walker = join(helper, "GravityWalker", GameType.SURVIVAL);
        ServerPlayer faller = join(helper, "GravityFaller", GameType.SURVIVAL);
        ServerPlayer creative = glider(helper, "GravityCreative", GameType.CREATIVE, 0.0);
        Runnable cleanUp = BodyTestKit.once(() -> leave(glider, walker, faller, creative));
        boolean waiting = false;
        try {
            faller.setOnGround(false);
            faller.setDeltaMovement(0.0, -1.0, 0.0);
            helper.runAfterDelay(2, () -> {
                boolean stillWaiting = false;
                try {
                    assertGravity(helper, glider, -0.4, "while gliding");
                    assertGravity(helper, walker, null, "while walking");
                    assertGravity(helper, faller, null, "while falling");
                    assertGravity(helper, creative, null, "on a creative glider");
                    glider.stopFallFlying();
                    helper.runAfterDelay(2, () -> {
                        try {
                            assertGravity(helper, glider, null, "2 ticks after the glide ended");
                        } finally {
                            cleanUp.run();
                        }
                        helper.succeed();
                    });
                    stillWaiting = true;
                } finally {
                    if (!stillWaiting) {
                        cleanUp.run();
                    }
                }
            });
            waiting = true;
        } finally {
            if (!waiting) {
                cleanUp.run();
            }
        }
    }

    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra2ABoostingRocketEndsPastTheCutoff(GameTestHelper helper) {
        ServerPlayer fast = glider(helper, "RocketFast", GameType.SURVIVAL, FAST);
        ServerPlayer slow = glider(helper, "RocketSlow", GameType.SURVIVAL, SLOW);
        FireworkRocketEntity fastRocket = attachRocket(helper, fast);
        FireworkRocketEntity slowRocket = attachRocket(helper, slow);
        Runnable cleanUp = BodyTestKit.once(() -> {
            fastRocket.discard();
            slowRocket.discard();
            leave(fast, slow);
        });
        boolean waiting = false;
        try {
            float health = fast.getHealth();
            helper.runAfterDelay(2, () -> {
                try {
                    helper.assertTrue(fastRocket.isRemoved(), "the rocket still boosts at 30 m/s");
                    helper.assertValueEqual(fast.getHealth(), health, "the glider's health after the rocket ended");
                    helper.assertFalse(slowRocket.isRemoved(), "the rocket ended at 10 m/s");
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

    @GameTest(environment = ELYTRA)
    public void elytra3ARocketPastTheCutoffIsNotUsedUp(GameTestHelper helper) {
        ServerPlayer fast = glider(helper, "UseFast", GameType.SURVIVAL, FAST);
        ServerPlayer slow = glider(helper, "UseSlow", GameType.SURVIVAL, SLOW);
        try {
            helper.assertTrue(YoltElytra.refusesRocket(fast), "a rocket isn't refused at 30 m/s");
            ItemStack fastRockets = useRocket(helper, fast);
            helper.assertValueEqual(fastRockets.getCount(), 5, "rockets left after one was refused");
            helper.assertTrue(rockets(helper, fast).isEmpty(), "a refused rocket was launched");

            helper.assertFalse(YoltElytra.refusesRocket(slow), "a rocket is refused at 10 m/s");
            ItemStack slowRockets = useRocket(helper, slow);
            helper.assertValueEqual(slowRockets.getCount(), 4, "rockets left after one was fired");
            helper.assertTrue(rockets(helper, slow).stream().anyMatch(HardcoreElytraGameTests::attached), "no rocket attached at 10 m/s");
        } finally {
            rockets(helper, fast).forEach(FireworkRocketEntity::discard);
            rockets(helper, slow).forEach(FireworkRocketEntity::discard);
            leave(fast, slow);
        }
        helper.succeed();
    }

    // With the cap at 0 too, nothing ends the rocket and nothing holds the glider back
    @GameTest(environment = ELYTRA_CUTOFF_ZERO, maxTicks = 20)
    public void elytraCutoffZeroIsOff(GameTestHelper helper) {
        ServerPlayer fast = settledGlider(helper, "CutoffOff", FAST);
        List<FireworkRocketEntity> fired = new ArrayList<>();
        Runnable cleanUp = BodyTestKit.once(() -> {
            fired.forEach(FireworkRocketEntity::discard);
            leave(fast);
        });
        boolean waiting = false;
        try {
            helper.assertFalse(YoltElytra.pastCutoff(fast), "past a cut-off of 0");
            int mark = OffsetTestKit.mark(fast);
            ItemStack rockets = useRocket(helper, fast);
            helper.assertValueEqual(rockets.getCount(), 4, "rockets left after one was fired");
            fired.addAll(rockets(helper, fast));
            helper.assertTrue(fired.stream().anyMatch(HardcoreElytraGameTests::attached), "no rocket attached at 30 m/s");
            helper.runAfterDelay(2, () -> {
                try {
                    helper.assertTrue(fired.stream().noneMatch(FireworkRocketEntity::isRemoved), "the rocket ended with the cut-off at 0");
                    helper.assertTrue(corrections(fast, mark).isEmpty(), "a correction with the speed cap at 0");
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

    // The hosted cap is hardcore.elytra.speedCap, 20 m/s by default. Test players never send a move, so the server's
    // last one says 30 m/s every tick, but a test player never answers a correction either, so only the first goes out:
    // it moves the player nowhere and sets their speed across the ground to 20 m/s the way they were going, and the
    // server's own place for them stays.
    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra2AGliderPastTheCapIsHeldToIt(GameTestHelper helper) {
        ServerPlayer fast = settledGlider(helper, "CapFast", FAST);
        Runnable cleanUp = BodyTestKit.once(() -> leave(fast));
        boolean waiting = false;
        try {
            Vec3 at = fast.position();
            int teleports = teleportCount(fast);
            int mark = OffsetTestKit.mark(fast);
            helper.runAfterDelay(2, () -> {
                try {
                    List<ClientboundPlayerPositionPacket> sent = corrections(fast, mark);
                    helper.assertValueEqual(sent.size(), 1, "corrections at 30 m/s over two ticks with none answered");
                    for (ClientboundPlayerPositionPacket correction : sent) {
                        helper.assertValueEqual(correction.change().position(), Vec3.ZERO, "a correction's step");
                        Vec3 velocity = correction.change().deltaMovement();
                        helper.assertTrue(velocity.distanceTo(new Vec3(1.0, 0.0, 0.0)) < CLOSE,
                                "a correction sets " + velocity + ", not 20 m/s east");
                    }
                    helper.assertValueEqual(fast.position(), at, "the glider's place on the server");
                    helper.assertValueEqual(teleportCount(fast), teleports, "the server's teleport count");
                    helper.assertTrue(waitingAt(fast) == null, "the server waits for a teleport");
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

    // Inside YOLT each position packet goes through the coordinate offset. A correction moves the client nowhere, so it
    // goes out as it is: the place the client is shown stays where it was. The client's accept of it, in the numbers it
    // is shown, is dropped as on a server with no offset, with the player's real place, their offset and the frame the
    // next move is read in all as they were.
    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra2ACorrectionMovesNoOneInAnyFrame(GameTestHelper helper) {
        ServerPlayer fast = OffsetTestKit.join(helper, "CapShifted", GameType.SURVIVAL);
        Runnable cleanUp = BodyTestKit.once(() -> leave(fast));
        boolean waiting = false;
        try {
            OffsetTestKit.settle(helper, fast);
            Offset offset = CoordinateOffsets.offset(fast);
            helper.assertFalse(offset.isZero(), "the player has no offset");
            Vec3 shown = OffsetTestKit.last(helper, fast, 0, ClientboundPlayerPositionPacket.class).change().position();
            Vec3 real = fast.position();
            helper.assertValueEqual(new Vec3(shown.x - offset.x(), shown.y, shown.z - offset.z()), real,
                    "the real place behind the shown one");
            fly(fast, FAST);
            int teleports = teleportCount(fast);
            int mark = OffsetTestKit.mark(fast);
            helper.runAfterDelay(2, () -> {
                try {
                    List<ClientboundPlayerPositionPacket> sent = corrections(fast, mark);
                    helper.assertFalse(sent.isEmpty(), "no correction at 30 m/s with an offset");
                    ClientboundPlayerPositionPacket correction = sent.getFirst();
                    // Taken as the client takes a position packet, gliding east and sinking at 6 m/s
                    PositionMoveRotation client = new PositionMoveRotation(shown, new Vec3(FAST, -0.3, 0.0), 180.0F, 10.0F);
                    PositionMoveRotation after = PositionMoveRotation.calculateAbsolute(client, correction.change(),
                            correction.relatives());
                    helper.assertValueEqual(after.position(), shown, "the place the client is shown after a correction");
                    helper.assertValueEqual(after.yRot(), 180.0F, "the way the client faces after a correction");
                    helper.assertValueEqual(after.xRot(), 10.0F, "the client's tilt after a correction");
                    helper.assertTrue(after.deltaMovement().distanceTo(new Vec3(1.0, -0.3, 0.0)) < CLOSE,
                            "the client's velocity after a correction is " + after.deltaMovement());

                    List<String> warned = warnings(() -> TestPlayers.receive(fast,
                            new ServerboundAcceptTeleportationPacket(correction.id(), shown.x, shown.y, shown.z, 180.0F, 10.0F)));
                    helper.assertTrue(warned.isEmpty(), "the accept of a correction logged " + warned);
                    helper.assertTrue(fast.level().getServer().getPlayerList().getPlayer(fast.getUUID()) == fast,
                            "the accept of a correction disconnected the player");
                    helper.assertValueEqual(fast.position(), real, "the player's real place after the accept");
                    helper.assertValueEqual(CoordinateOffsets.offset(fast), offset, "the offset after the accept");
                    helper.assertValueEqual(teleportCount(fast), teleports, "the server's teleport count");
                    helper.assertTrue(waitingAt(fast) == null, "the server waits for a teleport after the accept");
                    ServerboundMovePlayerPacket move = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(
                            OffsetTestKit.connection(fast), new ServerboundMovePlayerPacket.Pos(shown.x + 1.0, shown.y,
                                    shown.z, false, false));
                    helper.assertValueEqual(move.getX(0.0), real.x + 1.0, "the real x of a move after the accept");
                    helper.assertValueEqual(move.getZ(0.0), real.z, "the real z of a move after the accept");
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

    // The switch is read every tick: off mid-glide takes the gravity off at the next tick while the glide goes on, and a
    // rocket past the cut-off is left to boost
    @GameTest(environment = ELYTRA_SWITCH, maxTicks = 20)
    public void elytraSwitchedOffMidGlideDropsGravityModifier(GameTestHelper helper) {
        ServerPlayer glider = glider(helper, "GlideSwitched", GameType.SURVIVAL, FAST);
        HardcoreConfig.ElytraSection cfg = Settings.get().hardcore.elytra;
        boolean before = cfg.enabled;
        List<FireworkRocketEntity> fired = new ArrayList<>();
        Runnable cleanUp = BodyTestKit.once(() -> {
            cfg.enabled = before;
            fired.forEach(FireworkRocketEntity::discard);
            leave(glider);
        });
        boolean waiting = false;
        try {
            helper.runAfterDelay(2, () -> step(cleanUp, () -> {
                assertGravity(helper, glider, -0.4, "while gliding with the nerf on");
                helper.assertTrue(YoltElytra.refusesRocket(glider), "a rocket isn't refused at 30 m/s with the nerf on");
                cfg.enabled = false;
            }));
            helper.runAfterDelay(3, () -> step(cleanUp, () -> {
                helper.assertTrue(glider.isFallFlying(), "the glide ended");
                assertGravity(helper, glider, null, "a tick after the nerf went off mid-glide");
                helper.assertFalse(YoltElytra.refusesRocket(glider), "a rocket is refused at 30 m/s with the nerf off");
                fired.add(attachRocket(helper, glider));
            }));
            helper.runAfterDelay(5, () -> {
                try {
                    helper.assertFalse(fired.getFirst().isRemoved(), "the rocket ended past the cut-off with the nerf off");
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

    // Only rockets boosting the fast glider end: not another glider's rocket beside them, nor a rocket the fast glider
    // shot that flies free
    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra2SomeoneElsesRocketIsLeftAlone(GameTestHelper helper) {
        ServerPlayer fast = glider(helper, "RocketOwnFast", GameType.SURVIVAL, FAST);
        ServerPlayer other = glider(helper, "RocketOther", GameType.SURVIVAL, SLOW);
        FireworkRocketEntity boosting = attachRocket(helper, fast);
        FireworkRocketEntity othersRocket = attachRocket(helper, other);
        FireworkRocketEntity shot = new FireworkRocketEntity(helper.getLevel(), new ItemStack(Items.FIREWORK_ROCKET), fast,
                fast.getX() + 2.0, fast.getY(), fast.getZ(), true);
        helper.getLevel().addFreshEntity(shot);
        Runnable cleanUp = BodyTestKit.once(() -> {
            boosting.discard();
            othersRocket.discard();
            shot.discard();
            leave(fast, other);
        });
        boolean waiting = false;
        try {
            helper.assertTrue(othersRocket.distanceTo(fast) < ROCKET_REACH, "the other rocket is out of the fast glider's reach");
            helper.runAfterDelay(2, () -> {
                try {
                    helper.assertTrue(boosting.isRemoved(), "the fast glider's own rocket still boosts at 30 m/s");
                    helper.assertFalse(othersRocket.isRemoved(), "the other glider's rocket ended");
                    helper.assertFalse(shot.isRemoved(), "the rocket the fast glider shot ended");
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

    // A creative glider keeps vanilla's gravity until it plays by the rules again, mid-glide
    @GameTest(environment = ELYTRA, maxTicks = 20)
    public void elytra1CreativeGliderKeepsVanillaGravity(GameTestHelper helper) {
        ServerPlayer glider = glider(helper, "GlideCreative", GameType.CREATIVE, SLOW);
        Runnable cleanUp = BodyTestKit.once(() -> leave(glider));
        boolean waiting = false;
        try {
            helper.runAfterDelay(2, () -> step(cleanUp, () -> {
                assertGravity(helper, glider, null, "on a creative glider");
                glider.setGameMode(GameType.SURVIVAL);
                helper.assertTrue(glider.isFallFlying(), "the switch to survival ended the glide");
            }));
            helper.runAfterDelay(4, () -> {
                try {
                    assertGravity(helper, glider, -0.4, "after the switch to survival mid-glide");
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

    // A failed check ends the test at once, so the switch goes back and the player isn't left online for the batch
    private static void step(Runnable cleanUp, Runnable check) {
        try {
            check.run();
        } catch (RuntimeException e) {
            cleanUp.run();
            throw e;
        }
    }

    private static ServerPlayer join(GameTestHelper helper, String name, GameType mode) {
        ServerPlayer player = TestPlayers.join(helper, name, mode, AT);
        TestPlayers.markLoaded(player);
        return player;
    }

    // Wearing an elytra and gliding east at this many blocks per tick
    private static ServerPlayer glider(GameTestHelper helper, String name, GameType mode, double blocksPerTick) {
        ServerPlayer player = join(helper, name, mode);
        player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
        player.startFallFlying();
        player.setKnownMovement(new Vec3(blocksPerTick, 0.0, 0.0));
        return player;
    }

    private static FireworkRocketEntity attachRocket(GameTestHelper helper, ServerPlayer player) {
        FireworkRocketEntity rocket = new FireworkRocketEntity(helper.getLevel(), new ItemStack(Items.FIREWORK_ROCKET), player);
        helper.getLevel().addFreshEntity(rocket);
        return rocket;
    }

    // A stack of 5 in the main hand, used the way the use-item packet uses it; returns the stack in hand afterwards
    private static ItemStack useRocket(GameTestHelper helper, ServerPlayer player) {
        player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET, 5));
        player.gameMode.useItem(player, helper.getLevel(), player.getItemInHand(InteractionHand.MAIN_HAND), InteractionHand.MAIN_HAND);
        return player.getItemInHand(InteractionHand.MAIN_HAND);
    }

    // Every rocket this player launched
    private static List<FireworkRocketEntity> rockets(GameTestHelper helper, ServerPlayer player) {
        return helper.getLevel().getEntitiesOfClass(FireworkRocketEntity.class, player.getBoundingBox().inflate(ROCKET_REACH),
                rocket -> rocket.getOwner() == player && !rocket.isRemoved());
    }

    private static boolean attached(FireworkRocketEntity rocket) {
        return ((FireworkRocketInvoker) rocket).yoltElytraIsAttachedToEntity();
    }

    private static void assertGravity(GameTestHelper helper, ServerPlayer player, Double expected, String when) {
        AttributeModifier modifier = player.getAttribute(Attributes.GRAVITY).getModifier(YoltElytra.GRAVITY_MODIFIER);
        if (expected == null) {
            helper.assertTrue(modifier == null, "the gravity modifier is on " + when);
            return;
        }
        helper.assertTrue(modifier != null, "no gravity modifier " + when);
        helper.assertTrue(Math.abs(modifier.amount() - expected) < CLOSE, "gravity modifier " + modifier.amount() + " " + when
                + ", not " + expected);
        helper.assertValueEqual(modifier.operation(), AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL, "the gravity modifier's operation " + when);
    }

    // A glider whose client has accepted the join's teleport, as a real client does at once, so no teleport waits and
    // the speed cap corrects them
    private static ServerPlayer settledGlider(GameTestHelper helper, String name, double blocksPerTick) {
        ServerPlayer player = join(helper, name, GameType.SURVIVAL);
        OffsetTestKit.settle(helper, player);
        fly(player, blocksPerTick);
        return player;
    }

    // Wearing an elytra and gliding east at this many blocks per tick. The move is in before the glide starts, so the
    // move itself sends nothing and the mod's own tick is the first to see a glider past the cap.
    private static void fly(ServerPlayer player, double blocksPerTick) {
        player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
        player.setKnownMovement(new Vec3(blocksPerTick, 0.0, 0.0));
        player.startFallFlying();
    }

    // The speed cap's corrections sent from packet "from" on, told apart from teleports by their id
    private static List<ClientboundPlayerPositionPacket> corrections(ServerPlayer player, int from) {
        return OffsetTestKit.sent(player, from, ClientboundPlayerPositionPacket.class).stream()
                .filter(packet -> packet.id() == Integer.MAX_VALUE).toList();
    }

    private static Vec3 waitingAt(ServerPlayer player) {
        return ((TeleportWaitAccessor) player.connection).yoltElytraAwaitingPositionFromClient();
    }

    private static int teleportCount(ServerPlayer player) {
        return ((TeleportCountAccessor) player.connection).yoltTestAwaitingTeleport();
    }

    // Each warning or error any logger logs while the task runs
    private static List<String> warnings(Runnable task) {
        LoggerConfig root = ((LoggerContext) LogManager.getContext(false)).getConfiguration().getRootLogger();
        List<String> lines = new CopyOnWriteArrayList<>();
        AbstractAppender appender = new AbstractAppender("yolt-elytra-warnings", null, null, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (event.getLevel().isMoreSpecificThan(Level.WARN)) {
                    lines.add(event.getLoggerName() + ": " + event.getMessage().getFormattedMessage());
                }
            }
        };
        appender.start();
        root.addAppender(appender, null, null);
        try {
            task.run();
        } finally {
            root.removeAppender(appender.getName());
            appender.stop();
        }
        return List.copyOf(lines);
    }

    private static void leave(ServerPlayer... players) {
        for (ServerPlayer player : players) {
            TestPlayers.leave(player);
        }
    }
}
