package bobbynooby.dev.elytra;

import bobbynooby.dev.elytra.gametest.mixin.TeleportCountAccessor;
import bobbynooby.dev.elytra.mixin.FireworkRocketInvoker;
import bobbynooby.dev.elytra.mixin.TeleportWaitAccessor;
import bobbynooby.dev.elytra.shared.SettingsFile;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The mod on its own, with You Only Live Twice nowhere on the server: its own config file, its own command, and creative
 * players left out by its own rule. YOLT's GameTests cover the same elytra nerf hosted inside YOLT.
 * <p>
 * Each test swaps its settings in and puts them back within the same tick, and so does each test that writes the file,
 * so no other test ever sees them. A fake player isn't in the server's player list, so the mod's own tick never reaches
 * it: each test ticks its players itself. A glide is the flag the server sets when one starts, and the speed is the
 * movement the server keeps from the client's move packets, set the way the packet handler sets it.
 */
public class ElytraGameTests {
    private static final double CLOSE = 1e-9;
    // Blocks per tick: 30 m/s and 10 m/s, either side of the 20 m/s cut-off
    private static final double FAST = 1.5;
    private static final double SLOW = 0.5;
    private static final double ROCKET_REACH = 8.0;

    @GameTest
    public void standaloneWritesAndReadsItsOwnFile(GameTestHelper helper) {
        helper.assertFalse(YoltElytra.hosted(), "the mod is hosted, but nothing here hosts it");
        Path file = YoltElytra.configFile();
        helper.assertTrue(Files.isRegularFile(file), "no " + file + " after the server started");
        SettingsFile.Result<ElytraSettings> read = ElytraConfig.load(file, ElytraSettings.DEFAULTS);
        helper.assertFalse(read.failed(), "the file can't be read: " + read.notes());
        helper.assertValueEqual(read.settings(), YoltElytra.settings(), "the settings in use");
        helper.assertTrue(helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild("yolt-elytra") != null,
                "no /yolt-elytra on its own");
        helper.succeed();
    }

    // 0.6 times vanilla's gravity is vanilla's less 0.4 of it, and the modifier is transient, so no save holds it
    @GameTest
    public void gravityChangesOnlyWhileGliding(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer glider = glider(helper, "AloneGlider", GameType.SURVIVAL, SLOW);
        ServerPlayer walker = player(helper, "AloneWalker", GameType.SURVIVAL);
        try {
            Glide.tick(glider);
            Glide.tick(walker);
            assertGravity(helper, glider, -0.4, "while gliding");
            helper.assertTrue(gravity(glider).getPermanentModifiers().stream()
                    .noneMatch(modifier -> modifier.is(YoltElytra.GRAVITY_MODIFIER)), "the gravity modifier is saved with the player");
            assertGravity(helper, walker, null, "while walking");

            glider.stopFallFlying();
            Glide.tick(glider);
            assertGravity(helper, glider, null, "a tick after the glide ended");
        } finally {
            land(glider, walker);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The switch is read at every tick, so the gravity comes off at the next one while the glide goes on
    @GameTest
    public void aReloadThatTurnsItOffClearsIt(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Path file = YoltElytra.configFile();
        String original = read(file);
        ServerPlayer glider = glider(helper, "AloneReloaded", GameType.SURVIVAL, SLOW);
        try {
            Glide.tick(glider);
            assertGravity(helper, glider, -0.4, "before the reload");

            write(file, ElytraConfig.json(new ElytraSettings(false, 0.6, 20.0, 20.0)));
            SettingsFile.Result<ElytraSettings> result = YoltElytra.reload();
            helper.assertFalse(result.failed(), "the reload failed: " + result.notes());
            helper.assertFalse(YoltElytra.settings().enabled(), "the mod is still on after the reload");
            Glide.tick(glider);
            helper.assertTrue(glider.isFallFlying(), "the glide ended");
            assertGravity(helper, glider, null, "a tick after a reload turned it off");
        } finally {
            write(file, original);
            land(glider);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // Creative keeps vanilla's gravity, whether the player goes creative mid-glide or glides in creative from the start
    @GameTest
    public void aGliderWhoGoesCreativeLosesIt(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer glider = glider(helper, "AloneGoesCreative", GameType.SURVIVAL, SLOW);
        ServerPlayer creative = glider(helper, "AloneCreative", GameType.CREATIVE, SLOW);
        try {
            Glide.tick(glider);
            assertGravity(helper, glider, -0.4, "on a survival glider");
            glider.setGameMode(GameType.CREATIVE);
            helper.assertTrue(glider.isFallFlying(), "the switch to creative ended the glide");
            Glide.tick(glider);
            assertGravity(helper, glider, null, "a tick after the switch to creative");

            Glide.tick(creative);
            assertGravity(helper, creative, null, "on a glider in creative from the start");
        } finally {
            land(glider, creative);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A tick that throws, ahead of a glider in the loop the server's tick runs: the throw stays in the loop, and the glider
    // after it still gets its gravity. The error this logs is expected.
    @GameTest
    public void oneFailingTickLeavesTheNextPlayerGliding(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        AtomicInteger thrown = new AtomicInteger();
        String name = "AloneBroken";
        ServerPlayer broken = new FakePlayer(helper.getLevel(),
                new GameProfile(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name)) {
            @Override
            public boolean isFallFlying() {
                thrown.incrementAndGet();
                throw new IllegalStateException("a glide tick that fails, for the test");
            }
        };
        broken.setGameMode(GameType.SURVIVAL);
        ServerPlayer glider = glider(helper, "AloneAfterBroken", GameType.SURVIVAL, SLOW);
        try {
            Glide.tickAll(List.of(broken, glider));
            helper.assertValueEqual(thrown.get(), 1, "times the broken player's tick threw");
            assertGravity(helper, glider, -0.4, "on the player after one whose tick threw");
        } finally {
            land(glider);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // Each rocket is also used the way the use-item packet uses it, so the refusal is the one the rocket item makes: a
    // refused rocket isn't launched or used up, and one below the cut-off is vanilla's
    @GameTest
    public void aRocketIsRefusedPastTheCutoff(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer fast = glider(helper, "AloneRocketFast", GameType.SURVIVAL, FAST);
        ServerPlayer slow = glider(helper, "AloneRocketSlow", GameType.SURVIVAL, SLOW);
        try {
            helper.assertTrue(YoltElytra.refusesRocket(fast), "a rocket isn't refused at 30 m/s");
            helper.assertValueEqual(useRocket(helper, fast), InteractionResult.FAIL, "the use of a rocket at 30 m/s");
            helper.assertValueEqual(fast.getMainHandItem().getCount(), 5, "rockets left after one was refused");
            helper.assertTrue(rockets(helper, fast).isEmpty(), "a refused rocket was launched");

            helper.assertFalse(YoltElytra.refusesRocket(slow), "a rocket is refused at 10 m/s");
            useRocket(helper, slow);
            helper.assertValueEqual(slow.getMainHandItem().getCount(), 4, "rockets left after one was fired");
            helper.assertTrue(rockets(helper, slow).stream().anyMatch(ElytraGameTests::attached), "no rocket attached at 10 m/s");

            fast.stopFallFlying();
            helper.assertFalse(YoltElytra.refusesRocket(fast), "a rocket is refused at 30 m/s without a glide");
        } finally {
            rockets(helper, fast).forEach(FireworkRocketEntity::discard);
            rockets(helper, slow).forEach(FireworkRocketEntity::discard);
            land(fast, slow);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The cap ends a rocket boosting a glider past it, so with the cut-off off, or higher than the cap, a rocket fired past
    // the cap would be used up for a moment's push: it is refused there too. Under the cap it is fired, and a glider the
    // mod leaves out, or one not gliding, is never refused.
    @GameTest
    public void aRocketIsRefusedPastTheCap(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 0.0, 20.0));
        ServerPlayer fast = glider(helper, "AloneCapRocketFast", GameType.SURVIVAL, FAST);
        ServerPlayer slow = glider(helper, "AloneCapRocketSlow", GameType.SURVIVAL, SLOW);
        ServerPlayer creative = glider(helper, "AloneCapRocketFree", GameType.CREATIVE, FAST);
        try {
            helper.assertTrue(YoltElytra.refusesRocket(fast), "a rocket isn't refused at 30 m/s with the cut-off off");
            helper.assertValueEqual(useRocket(helper, fast), InteractionResult.FAIL, "the use of a rocket at 30 m/s");
            helper.assertValueEqual(fast.getMainHandItem().getCount(), 5, "rockets left after one was refused");
            helper.assertTrue(rockets(helper, fast).isEmpty(), "a refused rocket was launched");

            YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 40.0, 20.0));
            helper.assertTrue(YoltElytra.refusesRocket(fast), "a rocket isn't refused at 30 m/s with the cut-off at 40");
            helper.assertFalse(YoltElytra.refusesRocket(slow), "a rocket is refused at 10 m/s");
            useRocket(helper, slow);
            helper.assertValueEqual(slow.getMainHandItem().getCount(), 4, "rockets left after one was fired at 10 m/s");
            helper.assertFalse(YoltElytra.refusesRocket(creative), "a rocket is refused in creative");

            YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 0.0, 0.0));
            helper.assertFalse(YoltElytra.refusesRocket(fast), "a rocket is refused with the cut-off and the cap off");
            YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 0.0, 20.0));
            fast.stopFallFlying();
            helper.assertFalse(YoltElytra.refusesRocket(fast), "a rocket is refused at 30 m/s without a glide");
        } finally {
            rockets(helper, fast).forEach(FireworkRocketEntity::discard);
            rockets(helper, slow).forEach(FireworkRocketEntity::discard);
            land(fast, slow, creative);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A rocket boosting a glider past the cut-off is ended at the glider's tick, with no blast and no damage, and one
    // boosting a glider under it goes on. The rocket carries a star and the fast glider can be hurt, so a rocket that
    // exploded rather than ended would show in their health.
    @GameTest
    public void aBoostingRocketEndsPastTheCutoff(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer fast = glide(hurtable(helper, "AloneBoostFast"), FAST);
        ServerPlayer slow = glider(helper, "AloneBoostSlow", GameType.SURVIVAL, SLOW);
        FireworkRocketEntity fastRocket = attachRocket(helper, fast);
        FireworkRocketEntity slowRocket = attachRocket(helper, slow);
        try {
            float health = fast.getHealth();
            Glide.tick(fast);
            Glide.tick(slow);
            helper.assertTrue(fastRocket.isRemoved(), "the rocket still boosts at 30 m/s");
            helper.assertValueEqual(fast.getHealth(), health, "the glider's health after the rocket ended");
            helper.assertFalse(slowRocket.isRemoved(), "the rocket ended at 10 m/s");
        } finally {
            fastRocket.discard();
            slowRocket.discard();
            land(fast, slow);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // Only rockets boosting the fast glider end: not another glider's rocket beside them, nor a rocket the fast glider
    // shot that flies free
    @GameTest
    public void someoneElsesRocketIsLeftAlone(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer fast = glider(helper, "AloneOwnFast", GameType.SURVIVAL, FAST);
        ServerPlayer other = glider(helper, "AloneOther", GameType.SURVIVAL, SLOW);
        FireworkRocketEntity boosting = attachRocket(helper, fast);
        FireworkRocketEntity othersRocket = attachRocket(helper, other);
        FireworkRocketEntity shot = new FireworkRocketEntity(helper.getLevel(), new ItemStack(Items.FIREWORK_ROCKET), fast,
                fast.getX() + 2.0, fast.getY(), fast.getZ(), true);
        helper.getLevel().addFreshEntity(shot);
        try {
            helper.assertTrue(othersRocket.distanceTo(fast) < ROCKET_REACH, "the other rocket is out of the fast glider's reach");
            Glide.tick(fast);
            helper.assertTrue(boosting.isRemoved(), "the fast glider's own rocket still boosts at 30 m/s");
            helper.assertFalse(othersRocket.isRemoved(), "the other glider's rocket ended");
            helper.assertFalse(shot.isRemoved(), "the rocket the fast glider shot ended");
        } finally {
            boosting.discard();
            othersRocket.discard();
            shot.discard();
            land(fast, other);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The same 30 m/s that is past the default cut-off
    @GameTest
    public void aCutoffOfZeroNeverCuts(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        ServerPlayer fast = glider(helper, "AloneNoCutoff", GameType.SURVIVAL, FAST);
        try {
            helper.assertTrue(YoltElytra.pastCutoff(fast), "not past the default cut-off at 30 m/s");
            YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 0.0, 20.0));
            helper.assertFalse(YoltElytra.pastCutoff(fast), "past a cut-off of 0 at 30 m/s");
        } finally {
            land(fast);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // Past the cap the rocket ends and the client is sent the one packet that sets part of its velocity: it moves the
    // player nowhere, keeps their view and their vertical speed, and sets the speed across the ground to the cap, the
    // same way they were going. The server's own state is left alone: no teleport waits, none is used up.
    @GameTest
    public void aGliderPastTheCapIsHeldToIt(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapFast", GameType.SURVIVAL);
        FireworkRocketEntity rocket = null;
        try {
            glide(fast.player(), new Vec3(1.2, -0.4, -0.9));
            rocket = attachRocket(helper, fast.player());
            Vec3 at = fast.player().position();
            int teleports = teleportCount(fast.player());
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            helper.assertTrue(rocket.isRemoved(), "the rocket still boosts at 30 m/s");
            List<ClientboundPlayerPositionPacket> sent = fast.positionPackets(mark);
            helper.assertValueEqual(sent.size(), 1, "position packets sent past the cap");
            ClientboundPlayerPositionPacket correction = sent.getFirst();
            helper.assertValueEqual(correction.id(), Integer.MAX_VALUE, "the correction's id");
            helper.assertValueEqual(EnumSet.copyOf(correction.relatives()), EnumSet.of(Relative.X, Relative.Y,
                    Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y), "what the client keeps");
            helper.assertValueEqual(correction.change().position(), Vec3.ZERO, "the correction's step");
            helper.assertValueEqual(correction.change().yRot(), 0.0F, "the correction's turn");
            helper.assertValueEqual(correction.change().xRot(), 0.0F, "the correction's tilt");
            Vec3 velocity = correction.change().deltaMovement();
            helper.assertTrue(velocity.distanceTo(new Vec3(0.8, 0.0, -0.6)) < CLOSE,
                    "the velocity sent is " + velocity + ", not 20 m/s the way the glider goes");
            helper.assertValueEqual(fast.player().position(), at, "the glider's place on the server");
            helper.assertTrue(waitingAt(fast.player()) == null, "the server waits for a teleport");
            helper.assertValueEqual(teleportCount(fast.player()), teleports, "the server's teleport count");
        } finally {
            if (rocket != null) {
                rocket.discard();
            }
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // 20 m/s is at the cap, not past it
    @GameTest
    public void aGliderAtOrUnderTheCapIsLeftAlone(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined at = join(helper, "AloneCapAt", GameType.SURVIVAL);
        Joined slow = join(helper, "AloneCapSlow", GameType.SURVIVAL);
        try {
            glide(at.player(), new Vec3(0.0, -2.0, 1.0));
            glide(slow.player(), new Vec3(SLOW, 0.0, 0.0));
            int atMark = at.sentCount();
            int slowMark = slow.sentCount();
            Glide.tick(at.player());
            Glide.tick(slow.player());
            helper.assertTrue(at.positionPackets(atMark).isEmpty(), "a correction at 20 m/s");
            helper.assertTrue(slow.positionPackets(slowMark).isEmpty(), "a correction at 10 m/s");
        } finally {
            at.leave();
            slow.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // With the cap at 0 nothing is corrected. The cut-off still ends the rocket, and with it at 0 too the rocket goes on.
    @GameTest
    public void aCapOfZeroNeverHolds(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 20.0, 0.0));
        Joined fast = join(helper, "AloneNoCap", GameType.SURVIVAL);
        List<FireworkRocketEntity> rockets = new ArrayList<>();
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            rockets.add(attachRocket(helper, fast.player()));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            helper.assertTrue(rockets.getFirst().isRemoved(), "the cut-off didn't end the rocket with no cap");
            helper.assertTrue(fast.positionPackets(mark).isEmpty(), "a correction with the cap at 0");

            YoltElytra.swapForTesting(new ElytraSettings(true, 0.6, 0.0, 0.0));
            rockets.add(attachRocket(helper, fast.player()));
            Glide.tick(fast.player());
            helper.assertFalse(rockets.getLast().isRemoved(), "the rocket ended with the cut-off and the cap at 0");
            helper.assertTrue(fast.positionPackets(mark).isEmpty(), "a correction with the cut-off and the cap at 0");
        } finally {
            rockets.forEach(FireworkRocketEntity::discard);
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The cap is for survival gliders while the nerf is on: not with it off, not in creative, not without a glide
    @GameTest
    public void onlyAGliderTheNerfCountsIsHeld(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(new ElytraSettings(false, 0.6, 20.0, 20.0));
        Joined off = join(helper, "AloneCapOff", GameType.SURVIVAL);
        Joined creative = join(helper, "AloneCapCreative", GameType.CREATIVE);
        Joined walker = join(helper, "AloneCapWalker", GameType.SURVIVAL);
        try {
            glide(off.player(), new Vec3(FAST, 0.0, 0.0));
            int offMark = off.sentCount();
            Glide.tick(off.player());
            helper.assertTrue(off.positionPackets(offMark).isEmpty(), "a correction with the nerf off");

            YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
            glide(creative.player(), new Vec3(FAST, 0.0, 0.0));
            walker.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            int creativeMark = creative.sentCount();
            int walkerMark = walker.sentCount();
            Glide.tick(creative.player());
            Glide.tick(walker.player());
            helper.assertTrue(creative.positionPackets(creativeMark).isEmpty(), "a correction in creative");
            helper.assertTrue(walker.positionPackets(walkerMark).isEmpty(), "a correction without a glide");
        } finally {
            off.leave();
            creative.leave();
            walker.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A teleport sets the client's speed itself, and a correction sent after it would set the old speed back, so none
    // goes out until the client has accepted it. The rocket still ends.
    @GameTest
    public void noCorrectionWhileATeleportWaits(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapTeleport", GameType.SURVIVAL);
        FireworkRocketEntity rocket = null;
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            rocket = attachRocket(helper, fast.player());
            Vec3 to = fast.player().position().add(0.0, 5.0, 0.0);
            fast.player().connection.teleport(to.x, to.y, to.z, 0.0F, 0.0F);
            helper.assertTrue(waitingAt(fast.player()) != null, "the server doesn't wait for the teleport's accept");
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            helper.assertTrue(rocket.isRemoved(), "the rocket still boosts while a teleport waits");
            helper.assertTrue(fast.positionPackets(mark).isEmpty(), "a correction while a teleport waits");

            fast.accept(teleportCount(fast.player()), to);
            helper.assertTrue(waitingAt(fast.player()) == null, "the server still waits after the teleport's accept");
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(fast.positionPackets(mark).size(), 1, "corrections once the teleport was accepted");
        } finally {
            if (rocket != null) {
                rocket.discard();
            }
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The client answers a correction with an accept of its id, which the server never waits for. It drops it without a
    // word: no disconnect, nothing logged, no move, and its own teleport count stays. A real teleport waiting at the same
    // time still waits, and its own accept still ends the wait.
    @GameTest
    public void theAcceptOfACorrectionIsDropped(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapAccept", GameType.SURVIVAL);
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            List<ClientboundPlayerPositionPacket> sent = fast.positionPackets(mark);
            helper.assertValueEqual(sent.size(), 1, "corrections sent past the cap");
            ClientboundPlayerPositionPacket correction = sent.getFirst();
            Vec3 at = fast.player().position();
            int teleports = teleportCount(fast.player());
            // The check below would hear a warning: this one is expected in the log
            helper.assertFalse(warnings(() -> LoggerFactory.getLogger(ElytraGameTests.class).warn("a warning the test "
                    + "logs to show it hears them")).isEmpty(), "a warning logged on purpose wasn't heard");
            List<String> warned = warnings(() -> fast.accept(correction.id(), at.add(1.0, 0.0, 0.0)));
            helper.assertTrue(warned.isEmpty(), "the accept of a correction logged " + warned);
            helper.assertTrue(fast.online(), "the accept of a correction disconnected the player");
            helper.assertValueEqual(fast.player().position(), at, "the player's place after the accept of a correction");
            helper.assertValueEqual(teleportCount(fast.player()), teleports, "the teleport count after the accept");
            helper.assertTrue(waitingAt(fast.player()) == null, "the server waits for a teleport after the accept");

            Vec3 to = at.add(0.0, 5.0, 0.0);
            fast.player().connection.teleport(to.x, to.y, to.z, 0.0F, 0.0F);
            int waiting = teleportCount(fast.player());
            List<String> meanwhile = warnings(() -> fast.accept(correction.id(), at.add(1.0, 0.0, 0.0)));
            helper.assertTrue(meanwhile.isEmpty(), "the accept of a correction logged " + meanwhile + " while a teleport waits");
            helper.assertTrue(waitingAt(fast.player()) != null, "the accept of a correction ended a teleport's wait");
            helper.assertValueEqual(teleportCount(fast.player()), waiting, "the teleport count while a teleport waits");
            fast.accept(waiting, to);
            helper.assertTrue(waitingAt(fast.player()) == null, "the teleport's own accept didn't end its wait");
            helper.assertTrue(fast.online(), "the player was disconnected");
        } finally {
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The server only sees a move a while after the client made it, so moves past the cap keep coming in while a
    // correction is on its way. Each would set the speed of a move a round trip old, so only one goes out until the
    // client answers it.
    @GameTest
    public void oneCorrectionAtATime(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapOnce", GameType.SURVIVAL);
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            for (int move = 1; move <= 3; move++) {
                fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.1 * move));
                Glide.tick(fast.player());
            }
            helper.assertValueEqual(corrections(fast, mark), 1, "corrections with none answered");
        } finally {
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The client answers a correction with an accept of its id, and only the moves it sends after that were made at the
    // corrected speed. The last move in before the answer gets nothing, nor does a move under the cap after it, and the
    // next move past the cap after it gets the next correction.
    @GameTest
    public void theNextCorrectionWaitsForTheAnswerAndAMoveAfterIt(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapNext", GameType.SURVIVAL);
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            fast.accept(Integer.MAX_VALUE, fast.player().position());
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 1, "corrections for a move from before the answer");
            fast.player().setKnownMovement(new Vec3(SLOW, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 1, "corrections for a move under the cap after the answer");
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 2, "corrections for a move past the cap after the answer");
        } finally {
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // Only the accept of this mod's own correction ends its wait: not one of YOLT Hardcore's, whose id is -1, nor one
    // of an id the server doesn't wait for
    @GameTest
    public void anotherAcceptLeavesTheWait(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapOther", GameType.SURVIVAL);
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            fast.accept(-1, fast.player().position());
            fast.accept(teleportCount(fast.player()) + 5, fast.player().position());
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 1, "corrections after other accepts");
            helper.assertTrue(fast.online(), "the other accepts disconnected the player");
        } finally {
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The client answers a correction before a teleport sent after it, and the server takes no move until the
    // teleport's accept, so every move after that is new. A teleport ends the wait, and so does a change of dimension,
    // which is one.
    @GameTest
    public void aTeleportOrADimensionChangeEndsTheWait(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapMoved", GameType.SURVIVAL);
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            Vec3 to = fast.player().position().add(0.0, 5.0, 0.0);
            fast.player().connection.teleport(to.x, to.y, to.z, 0.0F, 0.0F);
            Glide.tick(fast.player());
            fast.accept(teleportCount(fast.player()), to);
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 2, "corrections once the teleport was accepted");

            ServerLevel nether = Objects.requireNonNull(helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER),
                    "no Nether on the test server");
            fast.player().teleportTo(nether, 0.5, 100.0, 0.5, Set.of(), 0.0F, 0.0F, true);
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            fast.accept(teleportCount(fast.player()), fast.player().position());
            fast.player().setKnownMovement(new Vec3(FAST, 0.0, 0.0));
            Glide.tick(fast.player());
            helper.assertValueEqual(corrections(fast, mark), 3, "corrections once the change of dimension was accepted");
        } finally {
            fast.leave();
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A respawn makes a new player on the same connection, and a rejoin a new player on a new one: neither waits for an
    // answer the old one was owed. The old correction's accept comes before the respawn's teleport's, as a client sends
    // them.
    @GameTest
    public void aRespawnOrARejoinStartsWithNoWait(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapBack", GameType.SURVIVAL);
        Joined again = null;
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            ServerPlayer back = helper.getLevel().getServer().getPlayerList().respawn(fast.player(), true,
                    Entity.RemovalReason.CHANGED_DIMENSION);
            back.connection.player = back;
            back.connection.resetPosition();
            fast = fast.as(back);
            fast.accept(Integer.MAX_VALUE, back.position());
            fast.accept(teleportCount(back), back.position());
            glide(back, new Vec3(FAST, 0.0, 0.0));
            Glide.tick(back);
            helper.assertValueEqual(corrections(fast, mark), 2, "corrections after a respawn");

            fast.leave();
            fast = null;
            again = join(helper, "AloneCapBack", GameType.SURVIVAL);
            glide(again.player(), new Vec3(FAST, 0.0, 0.0));
            int againMark = again.sentCount();
            Glide.tick(again.player());
            helper.assertValueEqual(corrections(again, againMark), 1, "corrections after a rejoin");
        } finally {
            if (fast != null) {
                fast.leave();
            }
            if (again != null) {
                again.leave();
            }
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A vanilla client answers every correction, but one that never does isn't waited for past two seconds. The test
    // player stays in the player list, so the mod's own tick corrects them again once the wait is over.
    @GameTest(maxTicks = 60)
    public void anUnansweredCorrectionIsWaitedForTwoSeconds(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Joined fast = join(helper, "AloneCapLimit", GameType.SURVIVAL);
        Runnable cleanUp = () -> {
            fast.leave();
            YoltElytra.swapForTesting(before);
        };
        try {
            glide(fast.player(), new Vec3(FAST, 0.0, 0.0));
            int mark = fast.sentCount();
            Glide.tick(fast.player());
            helper.runAfterDelay(InFlight.LIMIT_TICKS - 2, () -> {
                try {
                    helper.assertValueEqual(corrections(fast, mark), 1, "corrections just before the limit");
                } catch (RuntimeException e) {
                    cleanUp.run();
                    throw e;
                }
            });
            helper.runAfterDelay(InFlight.LIMIT_TICKS + 2, () -> {
                try {
                    helper.assertValueEqual(corrections(fast, mark), 2, "corrections just after the limit");
                } finally {
                    cleanUp.run();
                }
                helper.succeed();
            });
        } catch (RuntimeException e) {
            cleanUp.run();
            throw e;
        }
    }

    // Through the server's own dispatcher, as an op typing it would
    @GameTest
    public void theCommandShowsAndReloads(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Path file = YoltElytra.configFile();
        String original = read(file);
        try {
            List<String> said = new ArrayList<>();
            CommandSourceStack source = source(helper.getLevel().getServer(), said);
            helper.assertValueEqual(run(helper, source, "yolt-elytra"), 1, "/yolt-elytra");
            helper.assertTrue(said.contains("Elytra: glide gravity 0.6, rocket cut-off 20 m/s, speed cap 20 m/s"),
                    "it said " + said);

            said.clear();
            write(file, ElytraConfig.json(new ElytraSettings(false, 0.6, 20.0, 20.0)));
            helper.assertValueEqual(run(helper, source, "yolt-elytra reload"), 1, "/yolt-elytra reload");
            helper.assertTrue(said.contains("Reloaded yolt-elytra.json. The elytra nerf is off"), "it said " + said);
        } finally {
            write(file, original);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // The same source with the permissions the server gives a player who isn't an op. The file that would turn the mod
    // off proves the refused reload read nothing, and the op's reload of it proves it would have.
    @GameTest
    public void theCommandIsForOpsOnly(GameTestHelper helper) {
        ElytraSettings before = YoltElytra.swapForTesting(ElytraSettings.DEFAULTS);
        Path file = YoltElytra.configFile();
        String original = read(file);
        try {
            List<String> said = new ArrayList<>();
            CommandSourceStack op = source(helper.getLevel().getServer(), said);
            CommandSourceStack player = op.withPermission(LevelBasedPermissionSet.forLevel(PermissionLevel.ALL));
            refused(helper, player, "yolt-elytra");
            String off = ElytraConfig.json(new ElytraSettings(false, 0.6, 20.0, 20.0));
            write(file, off);
            refused(helper, player, "yolt-elytra reload");
            helper.assertTrue(said.isEmpty(), "it said " + said);
            helper.assertValueEqual(YoltElytra.settings(), ElytraSettings.DEFAULTS, "the settings after a refused reload");
            helper.assertValueEqual(read(file), off, "the file after a refused reload");

            helper.assertValueEqual(run(helper, op, "yolt-elytra"), 1, "/yolt-elytra as an op");
            helper.assertValueEqual(run(helper, op, "yolt-elytra reload"), 1, "/yolt-elytra reload as an op");
            helper.assertFalse(YoltElytra.settings().enabled(), "still on after an op reloaded a file that turns it off");
        } finally {
            write(file, original);
            YoltElytra.swapForTesting(before);
        }
        helper.succeed();
    }

    // A fake player for each name, in the game mode asked for. It stands in the test's own space, so a rocket it
    // launches is in a loaded chunk, where the test finds it and takes it away.
    private static ServerPlayer player(GameTestHelper helper, String name, GameType mode) {
        FakePlayer player = FakePlayer.get(helper.getLevel(),
                new GameProfile(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name));
        player.setGameMode(mode);
        player.setPos(helper.absoluteVec(new Vec3(1.5, 1.0, 1.5)));
        return player;
    }

    // A survival fake player of its own that damage reaches, which Fabric's fake players never take. Where player()
    // stands one.
    private static ServerPlayer hurtable(GameTestHelper helper, String name) {
        ServerPlayer player = new FakePlayer(helper.getLevel(),
                new GameProfile(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name)) {
            @Override
            public boolean isInvulnerableTo(ServerLevel level, DamageSource source) {
                return false;
            }
        };
        player.setGameMode(GameType.SURVIVAL);
        player.setPos(helper.absoluteVec(new Vec3(1.5, 1.0, 1.5)));
        return player;
    }

    // Wearing an elytra and gliding east at this many blocks per tick
    private static ServerPlayer glider(GameTestHelper helper, String name, GameType mode, double blocksPerTick) {
        return glide(player(helper, name, mode), blocksPerTick);
    }

    private static ServerPlayer glide(ServerPlayer player, double blocksPerTick) {
        player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
        player.startFallFlying();
        player.setKnownMovement(new Vec3(blocksPerTick, 0.0, 0.0));
        return player;
    }

    // Fabric may hand the same fake player to a later ask for its name, so what a test put on its players comes off
    private static void land(ServerPlayer... players) {
        for (ServerPlayer player : players) {
            player.stopFallFlying();
            player.setKnownMovement(Vec3.ZERO);
            player.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            player.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            gravity(player).removeModifier(YoltElytra.GRAVITY_MODIFIER);
        }
    }

    // A stack of 5 in the main hand, used the way the use-item packet uses it
    private static InteractionResult useRocket(GameTestHelper helper, ServerPlayer player) {
        player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET, 5));
        return player.gameMode.useItem(player, helper.getLevel(), player.getItemInHand(InteractionHand.MAIN_HAND),
                InteractionHand.MAIN_HAND);
    }

    // A rocket boosting the player, as one fired while gliding is. It carries a firework star, so it would hurt the
    // player if it exploded.
    private static FireworkRocketEntity attachRocket(GameTestHelper helper, ServerPlayer player) {
        ItemStack stack = new ItemStack(Items.FIREWORK_ROCKET);
        stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of(FireworkExplosion.DEFAULT)));
        FireworkRocketEntity rocket = new FireworkRocketEntity(helper.getLevel(), stack, player);
        helper.getLevel().addFreshEntity(rocket);
        return rocket;
    }

    // Every rocket this player launched
    private static List<FireworkRocketEntity> rockets(GameTestHelper helper, ServerPlayer player) {
        return helper.getLevel().getEntitiesOfClass(FireworkRocketEntity.class, player.getBoundingBox().inflate(ROCKET_REACH),
                rocket -> rocket.getOwner() == player && !rocket.isRemoved());
    }

    private static boolean attached(FireworkRocketEntity rocket) {
        return ((FireworkRocketInvoker) rocket).yoltElytraIsAttachedToEntity();
    }

    private static AttributeInstance gravity(ServerPlayer player) {
        return Objects.requireNonNull(player.getAttribute(Attributes.GRAVITY), "a player without a gravity attribute");
    }

    private static void assertGravity(GameTestHelper helper, ServerPlayer player, Double expected, String when) {
        AttributeModifier modifier = gravity(player).getModifier(YoltElytra.GRAVITY_MODIFIER);
        if (expected == null) {
            helper.assertTrue(modifier == null, "the gravity modifier is on " + when);
            return;
        }
        helper.assertTrue(modifier != null, "no gravity modifier " + when);
        helper.assertTrue(Math.abs(modifier.amount() - expected) < CLOSE, "gravity modifier " + modifier.amount() + " " + when
                + ", not " + expected);
        helper.assertValueEqual(modifier.operation(), AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL,
                "the gravity modifier's operation " + when);
    }

    // The server's own op source, with what it says caught in a list
    private static CommandSourceStack source(MinecraftServer server, List<String> said) {
        return server.createCommandSourceStack().withSource(new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                said.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        });
    }

    private static int run(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
        } catch (CommandSyntaxException e) {
            throw helper.assertionException("/" + command + " didn't parse: " + e.getMessage());
        }
    }

    // The dispatcher skips a node the source may not use, so the command is unknown to it, as vanilla answers any
    // command a player may not use
    private static void refused(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            int result = helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
            throw helper.assertionException("/" + command + " ran without op permission and returned " + result);
        } catch (CommandSyntaxException e) {
            helper.assertTrue(e.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand(),
                    "/" + command + " was refused as " + e.getMessage() + ", not as an unknown command");
        }
    }

    /**
     * A player joined on a connection of its own, as a client's is, so what the server sends them can be read and what a
     * client sends handled. They are in the server's player list, so each test takes them out before its tick ends.
     */
    private record Joined(ServerPlayer player, EmbeddedChannel channel) {
        int sentCount() {
            channel.flushOutbound();
            return channel.outboundMessages().size();
        }

        // Every position packet sent from message "from" on
        List<ClientboundPlayerPositionPacket> positionPackets(int from) {
            channel.flushOutbound();
            List<ClientboundPlayerPositionPacket> packets = new ArrayList<>();
            int index = 0;
            for (Object message : channel.outboundMessages()) {
                if (index++ >= from && message instanceof ClientboundPlayerPositionPacket packet) {
                    packets.add(packet);
                }
            }
            return packets;
        }

        // As a client answers a position packet, with the place it is at. Read through the connection, as a client's
        // packet is, and handled at once on the server thread.
        void accept(int id, Vec3 at) {
            channel.writeInbound(new ServerboundAcceptTeleportationPacket(id, at.x, at.y, at.z, 0.0F, 0.0F));
        }

        boolean online() {
            return channel.isOpen() && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
        }

        // The same connection with the player a respawn made on it
        Joined as(ServerPlayer back) {
            return new Joined(back, channel);
        }

        void leave() {
            player.level().getServer().getPlayerList().remove(player);
            channel.close();
        }
    }

    // The same steps as vanilla's test players, which are always creative
    private static Joined join(GameTestHelper helper, String name, GameType mode) {
        ServerLevel level = helper.getLevel();
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, profile, cookie.clientInformation());
        player.snapTo(helper.absoluteVec(new Vec3(1.5, 1.0, 1.5)), 0.0F, 0.0F);
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(mode);
        // The join's own teleport is accepted, as a client accepts it, so no teleport waits
        player.connection.resetPosition();
        Joined joined = new Joined(player, channel);
        joined.accept(teleportCount(player), player.position());
        return joined;
    }

    // Wearing an elytra and gliding with this movement, in blocks per tick. The move is in before the glide starts, so
    // the move itself sends nothing and the test's own tick is the first to see a glider past the cap.
    private static void glide(ServerPlayer player, Vec3 movement) {
        player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
        player.setKnownMovement(movement);
        player.startFallFlying();
    }

    // The speed cap's corrections sent from message "from" on, told apart from teleports by their id
    private static int corrections(Joined joined, int from) {
        return (int) joined.positionPackets(from).stream().filter(packet -> packet.id() == Integer.MAX_VALUE).count();
    }

    private static Vec3 waitingAt(ServerPlayer player) {
        return ((TeleportWaitAccessor) player.connection).yoltElytraAwaitingPositionFromClient();
    }

    private static int teleportCount(ServerPlayer player) {
        return ((TeleportCountAccessor) player.connection).yoltElytraTestAwaitingTeleport();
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

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
