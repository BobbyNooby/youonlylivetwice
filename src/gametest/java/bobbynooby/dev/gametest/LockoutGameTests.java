package bobbynooby.dev.gametest;

import bobbynooby.dev.bodies.BodyStore;
import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.hardcore.HardcoreStates;
import bobbynooby.dev.lockout.Cooldown;
import bobbynooby.dev.lockout.DeathLockout;
import bobbynooby.dev.lockout.DeathLog;
import bobbynooby.dev.lockout.DeathStore;
import bobbynooby.dev.lockout.UncountedDeaths;
import bobbynooby.dev.offline.OfflinePlayerData;
import bobbynooby.dev.visibility.PlayerCount;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserBanList;
import net.minecraft.server.players.UserBanListEntry;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

// Uses fresh random uuids, so tests never collide
public class LockoutGameTests {
    private static final SocketAddress ADDRESS = new InetSocketAddress("127.0.0.1", 25565);
    // A batch of its own: the join test keeps bodies on across ticks, so another test's logout would leave a body
    private static final String LOCKED_OUT_JOIN = "you-only-live-twice-gametest:locked_out_join";
    private static final int KICK_TICKS = 20;
    // Copies of the join test in a flake hunt all want bodies on until their kick
    private static final SharedHold KICK_BODIES = new SharedHold();
    // The GameTest server allows one player (GameTestServer.getMaxPlayers), and vanilla refuses "server full" before
    // our check runs. Batches run one at a time, so in this one no other test's player can be online.
    static final String LOGIN_CHECK = "you-only-live-twice-gametest:login_check";

    @GameTest(environment = LOGIN_CHECK)
    public void lockedOutPlayerIsRefusedAtLogin(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        DeathLockout.recordDeath(uuid, "Ghost");
        helper.assertTrue(refusedForLockout(loginRefusal(helper.getLevel().getServer(), new NameAndId(uuid, "Ghost"))),
                "locked-out player was not refused with the lockout message");
        helper.succeed();
    }

    // An offline-mode server knows a player only by the id vanilla makes from the name they type. So a locked-out,
    // cursed player who comes back under a new name is someone new to YOLT: let in, with no curse. A known limit; this
    // pins it, so a change to it is a choice.
    @GameTest(environment = LOGIN_CHECK)
    public void offlineNewNameGetsRoundTheLockoutAndTheCurse(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        GameProfile before = TestLogins.offline(SkinGameTests.uniqueName("Renamed"));
        GameProfile after = TestLogins.offline(SkinGameTests.uniqueName("Renamer"));
        DeathLockout.recordDeath(before.id(), before.name());
        HardcoreStates.update(before.id(), state -> state.curseHeartsLost = 3);
        try {
            helper.assertTrue(refusedForLockout(loginRefusal(server, new NameAndId(before.id(), before.name()))),
                    "the old name is not locked out");
            helper.assertValueEqual(HardcoreStates.read(before.id()).curseHeartsLost, 3, "hearts the old name has lost");
            helper.assertFalse(after.id().equals(before.id()), "the new name has the old name's id");
            helper.assertValueEqual(refusalKey(loginRefusal(server, new NameAndId(after.id(), after.name()))), "(let in)",
                    "the new name's login");
            helper.assertValueEqual(HardcoreStates.read(after.id()).curseHeartsLost, 0, "hearts the new name has lost");
        } finally {
            DeathLockout.revive(before.id(), "Test", "console");
            HardcoreStates.update(before.id(), state -> state.curseHeartsLost = 0);
        }
        helper.succeed();
    }

    // The test server holds one player, so with one online vanilla says "server full" first. A locked-out
    // player should still be told they are dead.
    @GameTest(environment = LOGIN_CHECK)
    public void lockoutBeatsServerFull(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer holder = TestPlayers.join(helper, "Holder", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        try {
            helper.assertTrue(server.getPlayerList().getPlayers().size() >= server.getMaxPlayers(), "the server is not full");
            DeathLockout.recordDeath(uuid, "Ghost");
            helper.assertTrue(refusedForLockout(loginRefusal(server, new NameAndId(uuid, "Ghost"))),
                    "a full server hid the lockout message");
        } finally {
            TestPlayers.leave(holder);
        }
        helper.succeed();
    }

    // Vanilla's own refusals before "server full" still win: a banned or unlisted player is told that, not that they died.
    // Once the ban is lifted, the lockout refuses them, so the death was there all along. The ban goes in the same tick.
    @GameTest(environment = LOGIN_CHECK)
    public void banBeatsLockout(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        NameAndId who = new NameAndId(UUID.randomUUID(), "Banned");
        DeathLockout.recordDeath(who.id(), who.name());
        UserBanList bans = server.getPlayerList().getBans();
        bans.add(new UserBanListEntry(who));
        try {
            helper.assertValueEqual(refusalKey(loginRefusal(server, who)), "multiplayer.disconnect.banned.reason",
                    "refusal of a banned player who is locked out");
        } finally {
            bans.remove(who);
        }
        helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused for the lockout once the ban is lifted");
        helper.succeed();
    }

    // The whitelist goes back off in the same tick
    @GameTest(environment = LOGIN_CHECK)
    public void whitelistBeatsLockout(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        NameAndId who = new NameAndId(UUID.randomUUID(), "Unlisted");
        DeathLockout.recordDeath(who.id(), who.name());
        boolean whitelistBefore = server.isUsingWhitelist();
        server.setUsingWhitelist(true);
        try {
            helper.assertValueEqual(refusalKey(loginRefusal(server, who)), "multiplayer.disconnect.not_whitelisted",
                    "refusal of an unlisted player who is locked out");
        } finally {
            server.setUsingWhitelist(whitelistBefore);
        }
        helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused for the lockout with the whitelist off");
        helper.succeed();
    }

    // "The server is full!" would give away that every slot is taken, while the server list shows nobody on. So a player
    // who never died is refused in other words, and in vanilla's own when the count isn't hidden.
    @GameTest(environment = LOGIN_CHECK)
    public void livingPlayerOnFullServerIsNotToldItIsFull(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        YoltConfig.HideSection hide = Settings.get().hide;
        boolean hiddenBefore = hide.serverPlayerCount;
        ServerPlayer holder = TestPlayers.join(helper, "Holder", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        try {
            helper.assertTrue(server.getPlayerList().getPlayers().size() >= server.getMaxPlayers(), "the server is not full");
            NameAndId living = new NameAndId(UUID.randomUUID(), "Living");
            hide.serverPlayerCount = true;
            Component refusal = loginRefusal(server, living);
            helper.assertTrue(refusal != null, "a living player was let into a full server");
            helper.assertValueEqual(refusal.getString(), PlayerCount.FULL_REFUSAL, "refusal of a living player on a full server");
            helper.assertFalse(refusal.getContents() instanceof TranslatableContents, "the refusal is still a vanilla line");
            hide.serverPlayerCount = false;
            helper.assertValueEqual(refusalKey(loginRefusal(server, living)), "multiplayer.disconnect.server_full",
                    "refusal of a living player on a full server whose count isn't hidden");
        } finally {
            hide.serverPlayerCount = hiddenBefore;
            TestPlayers.leave(holder);
        }
        helper.succeed();
    }

    // The lockout's lines and the full server's in the config's words, read as each refusal is made: the death message
    // and the wait filled in, the plain line for a death with no message
    @GameTest(environment = LOGIN_CHECK)
    public void refusalsTakeTheConfigsWords(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        YoltConfig.MessagesSection texts = Settings.get().messages;
        String diedBefore = texts.lockoutDied;
        String plainBefore = texts.lockoutDiedPlain;
        String waitBefore = texts.lockoutWait;
        String fullBefore = texts.serverFull;
        YoltConfig.HideSection hide = Settings.get().hide;
        boolean hiddenBefore = hide.serverPlayerCount;
        ServerPlayer holder = null;
        try {
            texts.lockoutDied = "\u00a74Gone: {death}";
            texts.lockoutDiedPlain = "\u00a74Gone.";
            texts.lockoutWait = "Back in {wait}, maybe.";
            UUID faller = UUID.randomUUID();
            DeathLockout.recordDeath(faller, "Faller", "Faller fell from a high place");
            Component refusal = loginRefusal(server, new NameAndId(faller, "Faller"));
            String text = refusal == null ? "" : refusal.getString();
            helper.assertTrue(text.startsWith("\u00a74Gone: Faller fell from a high place\nBack in ") && text.endsWith(", maybe."),
                    "login refusal: " + text);
            UUID quiet = UUID.randomUUID();
            DeathLockout.recordDeath(quiet, "Quiet");
            Component plain = loginRefusal(server, new NameAndId(quiet, "Quiet"));
            helper.assertTrue(plain != null && plain.getString().startsWith("\u00a74Gone.\nBack in "),
                    "login refusal with no death message: " + (plain == null ? null : plain.getString()));

            texts.serverFull = "\u00a77Not now.";
            holder = TestPlayers.join(helper, "WordsHolder", GameType.SURVIVAL, new BlockPos(1, 1, 1));
            helper.assertTrue(server.getPlayerList().getPlayers().size() >= server.getMaxPlayers(), "the server is not full");
            hide.serverPlayerCount = true;
            Component full = loginRefusal(server, new NameAndId(UUID.randomUUID(), "Living"));
            helper.assertValueEqual(full == null ? "" : full.getString(), "\u00a77Not now.", "refusal on a full server");
        } finally {
            texts.lockoutDied = diedBefore;
            texts.lockoutDiedPlain = plainBefore;
            texts.lockoutWait = waitBefore;
            texts.serverFull = fullBefore;
            hide.serverPlayerCount = hiddenBefore;
            if (holder != null) {
                TestPlayers.leave(holder);
            }
        }
        helper.succeed();
    }

    // The second line's wait is CooldownTest's; this pins what login shows from the death log
    @GameTest(environment = LOGIN_CHECK)
    public void loginRefusalShowsDeathMessage(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        DeathLockout.recordDeath(uuid, "Faller", "Faller fell from a high place");
        Component refusal = loginRefusal(helper.getLevel().getServer(), new NameAndId(uuid, "Faller"));
        String text = refusal == null ? "" : refusal.getString();
        helper.assertTrue(text.startsWith("You died: Faller fell from a high place\nTry again in "), "login refusal: " + text);
        helper.succeed();
    }

    @GameTest(environment = LOGIN_CHECK)
    public void revivedPlayerCanLogin(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        DeathLockout.recordDeath(uuid, "Ghost");
        helper.assertValueEqual(DeathLockout.revive(uuid, "Test", "console"), DeathLockout.ReviveResult.REVIVED, "revive result");
        helper.assertTrue(canLogin(helper, uuid), "revived player was refused");
        helper.succeed();
    }

    // The same player is refused first, with the switch on, so the login below is let in by the switch alone
    @GameTest(environment = LOGIN_CHECK)
    public void lockoutOffLetsEveryoneIn(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        DeathLockout.recordDeath(uuid, "Ghost");
        helper.assertTrue(refusedForLockout(loginRefusal(helper.getLevel().getServer(), new NameAndId(uuid, "Ghost"))),
                "player not refused with the lockout on");
        boolean before = Settings.get().deathLockout.enabled;
        Settings.get().deathLockout.enabled = false;
        try {
            helper.assertTrue(canLogin(helper, uuid), "player refused with the lockout off");
        } finally {
            Settings.get().deathLockout.enabled = before;
        }
        helper.succeed();
    }

    // The switch is checked inside recordDeath, so no caller can start a lockout while it's off
    @GameTest(environment = LOGIN_CHECK)
    public void lockoutOffRecordsNoDeath(GameTestHelper helper) {
        UUID uuid = UUID.randomUUID();
        boolean before = Settings.get().deathLockout.enabled;
        Settings.get().deathLockout.enabled = false;
        try {
            DeathLockout.recordDeath(uuid, "Ghost");
        } finally {
            Settings.get().deathLockout.enabled = before;
        }
        helper.assertTrue(canLogin(helper, uuid), "death recorded with the lockout off");
        helper.succeed();
    }

    // A closed store makes every query throw, like a failing database would. Its folder goes when the test ends.
    @GameTest
    public void storeFailureLetsPlayerIn(GameTestHelper helper) throws IOException {
        UUID uuid = UUID.randomUUID();
        try (OwnStore broken = new OwnStore()) {
            broken.store().close();
            helper.assertTrue(DeathLockout.refusal(uuid, "Test") == null, "player refused while the store is failing");
            DeathLockout.recordDeath(uuid, "Ghost");
            helper.assertValueEqual(DeathLockout.revive(uuid, "Test", "console"), DeathLockout.ReviveResult.FAILED, "revive result on a failing store");
        }
        helper.succeed();
    }

    // A death recorded while the lockout was on counts again once it is back on, though the player joined and played
    // while it was off
    @GameTest(environment = LOGIN_CHECK)
    public void lockoutOffThenOnStillRefuses(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "OffOn" + uuid.toString().substring(0, 8));
        NameAndId who = new NameAndId(uuid, profile.name());
        YoltConfig.DeathLockoutSection lockout = Settings.get().deathLockout;
        boolean before = lockout.enabled;
        try {
            lockout.enabled = true;
            DeathLockout.recordDeath(uuid, who.name(), who.name() + " was slain");
            helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused with the lockout on");

            lockout.enabled = false;
            helper.assertTrue(loginRefusal(server, who) == null, "refused with the lockout off");
            TestPlayers.leave(TestPlayers.join(helper, profile, GameType.SURVIVAL, new BlockPos(1, 1, 1)));

            lockout.enabled = true;
            Component refusal = loginRefusal(server, who);
            String text = refusal == null ? "" : refusal.getString();
            helper.assertTrue(text.startsWith("You died: " + who.name() + " was slain\nTry again in "),
                    "refusal once the lockout is back on: " + text);
        } finally {
            lockout.enabled = before;
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) {
                TestPlayers.leave(online);
            }
        }
        helper.succeed();
    }

    // With no death store, as when it could not be opened at startup, the lockout lets everyone in rather than no one.
    // The death is still there once the store is back.
    @GameTest(environment = LOGIN_CHECK)
    public void missingDeathStoreLetsLockedOutPlayerIn(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        NameAndId who = new NameAndId(UUID.randomUUID(), "Ghost");
        DeathLockout.recordDeath(who.id(), who.name());
        helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused with the store there");
        DeathStore real = DeathLockout.swapStoreForTesting(null);
        try {
            helper.assertTrue(loginRefusal(server, who) == null, "refused with no death store");
        } finally {
            DeathLockout.swapStoreForTesting(real);
        }
        helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused once the store is back");
        helper.succeed();
    }

    // Another program holding the database's write lock, as a backup tool or an SQLite browser can: the check waits
    // out the store's short read wait, fails, and lets the player in rather than keeping everyone out. A death recorded
    // meanwhile waits the longer write wait, and the next check is still quick.
    @GameTest(environment = LOGIN_CHECK)
    public void lockedDeathStoreLetsLockedOutPlayerIn(GameTestHelper helper) throws IOException, SQLException {
        MinecraftServer server = helper.getLevel().getServer();
        NameAndId who = new NameAndId(UUID.randomUUID(), "Ghost");
        try (OwnStore own = new OwnStore()) {
            DeathLockout.recordDeath(who.id(), who.name());
            helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused with the database free");
            long readMillis;
            long writeMillis;
            long nextReadMillis;
            try (Connection lock = DriverManager.getConnection(own.url()); Statement statement = lock.createStatement()) {
                statement.execute("BEGIN EXCLUSIVE");
                long start = System.nanoTime();
                helper.assertTrue(loginRefusal(server, who) == null, "refused while the database is locked");
                readMillis = (System.nanoTime() - start) / 1_000_000;
                start = System.nanoTime();
                DeathLockout.recordDeath(UUID.randomUUID(), "Locked");
                writeMillis = (System.nanoTime() - start) / 1_000_000;
                start = System.nanoTime();
                helper.assertTrue(loginRefusal(server, who) == null, "refused while the database is still locked");
                nextReadMillis = (System.nanoTime() - start) / 1_000_000;
                statement.execute("ROLLBACK");
            }
            // DeathStore waits 250 ms for a read and 3 s for a write. The lower bounds prove the waits; the upper ones
            // only that a read doesn't take the write's wait, with room for a runner that stalls
            helper.assertTrue(readMillis >= 200 && readMillis < 2500, "the login check waited " + readMillis + " ms");
            helper.assertTrue(writeMillis >= 2500, "the death's write waited only " + writeMillis + " ms");
            helper.assertTrue(nextReadMillis >= 200 && nextReadMillis < 2500,
                    "the login check after the write waited " + nextReadMillis + " ms");
            helper.assertTrue(refusedForLockout(loginRefusal(server, who)), "not refused once the lock is gone");
        }
        helper.succeed();
    }

    // Ops get no way round the lockout, not even from their own /yolt kill; the console's /yolt unkill lets them back in
    @GameTest(environment = LOGIN_CHECK)
    public void opCanLockThemselvesOut(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer op = TestPlayers.join(helper, "SelfKill", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        NameAndId who = op.nameAndId();
        try {
            TestPlayers.op(op);
            TestPlayers.markLoaded(op);
            helper.assertValueEqual(SkinGameTests.console(op.createCommandSourceStack(), "yolt kill " + who.name()),
                    List.of("Killed " + who.name() + "."), "the op's own /yolt kill");
            helper.assertTrue(op.isDeadOrDying(), "the op did not die");
            // Gone before the kick comes, and still an op
            TestPlayers.leave(op);
            helper.assertTrue(server.getPlayerList().isOp(who), "the op is no longer an op");

            Component refusal = loginRefusal(server, who);
            String text = refusal == null ? "" : refusal.getString();
            helper.assertTrue(text.startsWith("You died: " + who.name() + " was killed\nTry again in "), "the op's login refusal: " + text);
            helper.assertValueEqual(SkinGameTests.console(server, "yolt unkill " + who.name()), List.of("Revived " + who.name() + "."),
                    "the console's /yolt unkill");
            helper.assertTrue(loginRefusal(server, who) == null, "the op is still refused after the console's unkill");
        } finally {
            TestPlayers.deop(op);
            leaveIfOnline(op);
            BodyTestKit.removeGraves(helper, who.id());
        }
        helper.succeed();
    }

    // The End's void hurts a player 4 at a time, every 10 ticks or so, until they die, and then once in a while after.
    // One death, recorded once, with the void as its cause. Graves are off for it, in this tick: the grave side is
    // VoidGraveGameTests'.
    @GameTest(dimension = "minecraft:the_end")
    public void endVoidDeathIsRecordedOnce(GameTestHelper helper) throws IOException, SQLException {
        ServerLevel end = helper.getLevel();
        helper.assertValueEqual(end.dimension(), Level.END, "the test's dimension");
        ServerPlayer player = TestPlayers.join(helper, "EndVoid", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        String name = player.getGameProfile().name();
        YoltConfig.GravesSection graves = Settings.get().graves;
        boolean gravesBefore = graves.enabled;
        try (OwnStore own = new OwnStore()) {
            player.snapTo(player.getX(), end.getMinY() - 70, player.getZ());
            TestPlayers.markLoaded(player);
            int hits = 0;
            graves.enabled = false;
            try {
                // Each hit stands in for the ten ticks between two of the void's hits, which let the next one through
                while (!player.isDeadOrDying() && hits < 10) {
                    hitByVoid(end, player);
                    hits++;
                }
                for (int i = 0; i < 3; i++) {
                    hitByVoid(end, player);
                }
            } finally {
                graves.enabled = gravesBefore;
            }
            helper.assertTrue(player.isDeadOrDying(), "the void did not kill the player in " + hits + " hits");
            helper.assertTrue(hits > 1, "the first hit killed the player, so no hit before the death was tried");
            helper.assertValueEqual(own.rows(player.getUUID()),
                    List.of(name + " fell out of the world | " + Settings.get().deathLockout.cooldownDays), "death rows");
        } finally {
            leaveIfOnline(player);
        }
        helper.succeed();
    }

    // The newest death decides, even one shorter than the death before it. Both in this tick, the second after a
    // respawn, as for a player whose first death didn't kick them. The days go back in this tick too.
    @GameTest
    public void laterOfTwoDeathsCounts(GameTestHelper helper) throws IOException, SQLException {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = TestPlayers.join(helper, "Twice", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        String name = player.getGameProfile().name();
        YoltConfig.DeathLockoutSection lockout = Settings.get().deathLockout;
        int daysBefore = lockout.cooldownDays;
        try (OwnStore own = new OwnStore()) {
            GraveDeathGameTests.respawnBesideTest(helper, player);
            lockout.cooldownDays = 7;
            killWithoutGrave(helper, player);
            // The client's respawn, which also ends the connection's wait for one; until then the player can't be hurt
            player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            ServerPlayer back = level.getServer().getPlayerList().getPlayer(uuid);
            helper.assertTrue(back != null && back != player, "the player did not respawn");
            TestPlayers.markLoaded(back);
            lockout.cooldownDays = 1;
            YoltConfig.GravesSection graves = Settings.get().graves;
            boolean gravesBefore = graves.enabled;
            graves.enabled = false;
            try {
                back.hurtServer(level, level.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
            } finally {
                graves.enabled = gravesBefore;
                lockout.cooldownDays = daysBefore;
            }
            helper.assertTrue(back.isDeadOrDying(), "the respawned player did not die");

            helper.assertValueEqual(own.rows(uuid), List.of(name + " was killed | 7", name + " fell out of the world | 1"), "death rows");
            String refusal = refusalText(uuid);
            helper.assertTrue(refusal.startsWith("You died: " + name + " fell out of the world\nTry again in "), "refusal: " + refusal);
            DeathLog newest = DeathLockout.newestDeath(uuid);
            helper.assertTrue(newest != null && Cooldown.remainingMillis(newest, System.currentTimeMillis()) <= Duration.ofDays(1).toMillis(),
                    "the wait is longer than the newest death's day: " + refusal);
        } finally {
            lockout.cooldownDays = daysBefore;
            leaveIfOnline(player);
        }
        helper.succeed();
    }

    // A death recorded after the login check, as when a body dies while its owner's spawn area loads. A test player
    // joins without the login check, like a player who passed it before the death.
    @GameTest(maxTicks = KICK_TICKS, environment = LOCKED_OUT_JOIN)
    public void lockedOutJoinerIsKicked(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "Late" + uuid.toString().substring(0, 8));
        // On until the kick's logout, so a body that logout wrongly left would show
        KICK_BODIES.take(() -> {
            YoltConfig.BodiesSection kept = Settings.get().bodies;
            return () -> Settings.get().bodies = kept;
        });
        Settings.get().bodies = new YoltConfig.BodiesSection();
        Runnable cleanUp = BodyTestKit.once(() -> {
            KICK_BODIES.release();
            BodyTestKit.cleanUp(helper, uuid);
        });
        boolean waiting = false;
        try {
            DeathLockout.recordDeath(uuid, profile.name());
            ServerPlayer player = TestPlayers.join(helper, profile, GameType.SURVIVAL, new BlockPos(1, 1, 1));
            // The kick waits for the end of the tick, so the rest of the join still runs
            helper.assertTrue(server.getPlayerList().getPlayer(uuid) == player, "kicked inside the join");
            // The kick is a queued task, which a busy server can hold for a few ticks, so this waits for it up to the
            // last tick, which checks whatever there is
            helper.onEachTick(() -> {
                if (server.getPlayerList().getPlayer(uuid) != null && helper.getTick() < KICK_TICKS - 1) {
                    return;
                }
                try {
                    helper.assertTrue(server.getPlayerList().getPlayer(uuid) == null, "locked-out joiner was not kicked");
                    helper.assertTrue(BodyStore.get(server).byOwner(uuid).isEmpty(), "the kick left a body");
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

    // A revive in the same tick as the death, before the kick runs
    @GameTest(maxTicks = 20)
    public void reviveInSameTickCancelsKick(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "Saved", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        boolean waiting = false;
        try {
            killWithoutGrave(helper, player);
            helper.assertValueEqual(DeathLockout.revive(player.getUUID(), "Test", "console"), DeathLockout.ReviveResult.REVIVED, "revive result");
            assertStillOnlineLater(helper, player);
            waiting = true;
        } finally {
            if (!waiting) {
                leaveIfOnline(player);
            }
        }
    }

    // No wait means nothing to keep the player out for. Only this death has 0 days; the setting goes back at once.
    @GameTest(maxTicks = 20)
    public void zeroDayDeathDoesNotKick(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "NoWait", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        YoltConfig.DeathLockoutSection lockout = Settings.get().deathLockout;
        int daysBefore = lockout.cooldownDays;
        boolean waiting = false;
        try {
            lockout.cooldownDays = 0;
            try {
                killWithoutGrave(helper, player);
            } finally {
                lockout.cooldownDays = daysBefore;
            }
            assertStillOnlineLater(helper, player);
            waiting = true;
        } finally {
            if (!waiting) {
                leaveIfOnline(player);
            }
        }
    }

    // /kill's own message, so a fallback "<name> died" can't pass for it
    @GameTest(maxTicks = 20)
    public void kickAtDeathShowsDeathMessage(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Kicked", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        String name = player.getGameProfile().name();
        boolean waiting = false;
        try {
            killWithoutGrave(helper, player);
            // A server running behind still runs queued tasks within 4 ticks
            helper.runAfterDelay(5, () -> {
                try {
                    helper.assertTrue(server.getPlayerList().getPlayer(uuid) == null, "the dead player was not kicked");
                    String reason = disconnectReason(player);
                    helper.assertTrue(reason.startsWith("You died: " + name + " was killed\nTry again in "), "kick reason: " + reason);
                } finally {
                    leaveIfOnline(player);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                leaveIfOnline(player);
            }
        }
    }

    // A server running behind can handle the client's respawn before the kick runs, so the player object the death
    // had is gone by then. The kick must still reach the player, so a check that skips a removed player object would
    // let a dead player stay.
    @GameTest(maxTicks = 20)
    public void kickFindsAPlayerWhoRespawnedFirst(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Quick", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        boolean waiting = false;
        try {
            GraveDeathGameTests.respawnBesideTest(helper, player);
            killWithoutGrave(helper, player);
            player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            ServerPlayer back = server.getPlayerList().getPlayer(uuid);
            helper.assertTrue(back != null && back != player, "the player did not respawn");
            helper.runAfterDelay(5, () -> {
                try {
                    helper.assertTrue(server.getPlayerList().getPlayer(uuid) == null, "the respawned player was not kicked");
                } finally {
                    leaveIfOnline(player);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                leaveIfOnline(player);
            }
        }
    }

    // A death in creative doesn't count: no grave, no death record and no lockout, no XP dropped, and the respawn hands
    // the items, XP and score back the way keepInventory would, each once. A second player with no items at all keeps
    // their XP too. All in one tick.
    @GameTest
    public void creativeDeathKeepsItemsNoLockout(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Creative", GameType.CREATIVE, new BlockPos(1, 1, 1));
        ServerPlayer bare = TestPlayers.join(helper, "CreativeXp", GameType.CREATIVE, new BlockPos(5, 1, 5));
        UUID uuid = player.getUUID();
        try {
            helper.assertFalse(Settings.get().deathLockout.countCreativeAndSpectatorDeaths, "creative deaths count by default");
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            player.giveExperienceLevels(10);
            player.setScore(5);
            bare.giveExperienceLevels(7);
            BlockPos at = player.blockPosition();
            BlockPos bareAt = bare.blockPosition();
            GraveDeathGameTests.respawnBesideTest(helper, player);
            GraveDeathGameTests.respawnBesideTest(helper, bare);
            for (ServerPlayer dying : List.of(player, bare)) {
                TestPlayers.markLoaded(dying);
                dying.kill(dying.level());
                helper.assertTrue(dying.isDeadOrDying(), "a creative player did not die");
            }
            helper.assertTrue(BodyTestKit.gravesOf(helper, uuid).isEmpty(), "a creative death made a grave");
            helper.assertTrue(DeathLockout.newestDeath(uuid) == null, "a creative death was recorded");
            helper.assertTrue(DeathLockout.refusal(uuid, "Test") == null, "a creative death locked the player out");
            helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, Items.DIAMOND, at, 3.0), 0, "diamonds dropped");
            helper.assertValueEqual(orbsNear(helper, at) + orbsNear(helper, bareAt), 0, "XP orbs dropped");

            ServerPlayer back = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(back.getInventory().countItem(Items.DIAMOND), 3, "diamonds after the respawn");
            helper.assertValueEqual(back.getInventory().countItem(Items.IRON_HELMET), 1, "helmets after the respawn");
            helper.assertTrue(back.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "the helmet is not worn after the respawn");
            helper.assertValueEqual(back.experienceLevel, 10, "XP level after the respawn");
            helper.assertValueEqual(back.getScore(), 5, "score after the respawn");
            helper.assertFalse(back.entityTags().contains(UncountedDeaths.MARK), "the respawned player still has the death's mark");
            ServerPlayer bareBack = TestPlayers.respawn(bare, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(bareBack.experienceLevel, 7, "XP level after the respawn of the player with no items");
        } finally {
            leaveIfOnline(player);
            leaveIfOnline(bare);
            BodyTestKit.removeGraves(helper, uuid);
            BodyTestKit.removeGraves(helper, bare.getUUID());
        }
        helper.succeed();
    }

    // Bug 4 of the edge-case analysis: a spectator below the world dies of the void's damage, which gets through a
    // spectator's invulnerability. That death doesn't count, so they are not locked out, and vanilla gives the items back.
    @GameTest
    public void spectatorVoidDeathNoLockout(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Spectator", GameType.SPECTATOR, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 2));
            GraveDeathGameTests.respawnBesideTest(helper, player);
            BlockPos column = helper.absolutePos(new BlockPos(1, 1, 1));
            player.snapTo(column.getX() + 0.5, helper.getLevel().getMinY() - 70, column.getZ() + 0.5);
            TestPlayers.markLoaded(player);
            player.hurtServer(helper.getLevel(), helper.getLevel().damageSources().fellOutOfWorld(), Float.MAX_VALUE);
            helper.assertTrue(player.isDeadOrDying(), "the spectator did not die in the void");
            helper.assertTrue(DeathLockout.newestDeath(uuid) == null, "a spectator's death was recorded");
            helper.assertTrue(DeathLockout.refusal(uuid, "Test") == null, "a spectator's death locked them out");
            helper.assertTrue(BodyTestKit.gravesOf(helper, uuid).isEmpty(), "a spectator's death made a grave");

            ServerPlayer back = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(back.getInventory().countItem(Items.DIAMOND), 2, "diamonds after the respawn");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
        }
        helper.succeed();
    }

    // With the switch on, a creative death counts like any other: the items go into the grave and the lockout starts.
    // The switch goes back in the same tick, and the player leaves before the kick comes.
    @GameTest
    public void countCreativeDeathsSwitchOn(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Counted", GameType.CREATIVE, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        YoltConfig.DeathLockoutSection lockout = Settings.get().deathLockout;
        boolean countBefore = lockout.countCreativeAndSpectatorDeaths;
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 2));
            TestPlayers.markLoaded(player);
            lockout.countCreativeAndSpectatorDeaths = true;
            try {
                player.kill(player.level());
            } finally {
                lockout.countCreativeAndSpectatorDeaths = countBefore;
            }
            helper.assertTrue(player.isDeadOrDying(), "the creative player did not die");
            helper.assertValueEqual(GraveAsserts.countInGraves(server, uuid, Items.DIAMOND), 2, "diamonds in the graves");
            helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 0, "diamonds left on the player");
            helper.assertTrue(refusedForLockout(DeathLockout.refusal(uuid, "Test")), "the counted death did not lock the player out");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
        }
        helper.succeed();
    }

    // /yolt kill of a player who logged out in creative: dead in the save with the items and XP still there, no grave and
    // no record, and the reply says why. Their rejoin loads that save, and the respawn hands the items, XP and score back.
    @GameTest
    public void offlineCreativeKillKeepsItems(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "AwayCreative", GameType.CREATIVE, new BlockPos(1, 1, 1));
        GameProfile profile = player.getGameProfile();
        UUID uuid = player.getUUID();
        String name = profile.name();
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 4));
            player.giveExperienceLevels(8);
            player.setScore(3);
            GraveDeathGameTests.respawnBesideTest(helper, player);
            // Saved with the diamonds, the XP and the respawn point
            TestPlayers.leave(player);
            helper.assertValueEqual(SkinGameTests.console(server, "yolt kill " + name),
                    List.of("Killed " + name + ". They were in creative or spectator mode, so the death doesn't count."), "command output");
            CompoundTag saved = OfflinePlayerData.load(server, player.nameAndId()).orElseThrow();
            helper.assertValueEqual(saved.getFloatOr("Health", -1.0F), 0.0F, "saved health");
            helper.assertValueEqual(GraveAsserts.count(OfflinePlayerData.takeInventory(saved, server.registryAccess(), name), Items.DIAMOND), 4,
                    "diamonds in the save");
            helper.assertTrue(BodyTestKit.gravesOf(helper, uuid).isEmpty(), "the kill made a grave");
            helper.assertTrue(DeathLockout.newestDeath(uuid) == null, "the kill was recorded");

            ServerPlayer back = TestPlayers.rejoin(helper, profile, GameType.CREATIVE, new BlockPos(1, 1, 1));
            helper.assertTrue(back.isDeadOrDying(), "the player did not come back dead");
            ServerPlayer respawned = TestPlayers.respawn(back, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(respawned.getInventory().countItem(Items.DIAMOND), 4, "diamonds after the respawn");
            helper.assertValueEqual(respawned.experienceLevel, 8, "XP level after the respawn");
            helper.assertValueEqual(respawned.getScore(), 3, "score after the respawn");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
        }
        helper.succeed();
    }

    // A mark this death didn't make, from /tag say, hands nothing back: a death that counts takes it off, so the respawn
    // gives back no XP or score, while the death drops its XP as usual. All in one tick, and the player leaves before
    // the kick comes.
    @GameTest
    public void countedDeathDropsStrayMark(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Marked", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        BlockPos at = player.blockPosition();
        try {
            player.giveExperienceLevels(10);
            player.setScore(5);
            player.addTag(UncountedDeaths.MARK);
            GraveDeathGameTests.respawnBesideTest(helper, player);
            TestPlayers.markLoaded(player);
            player.kill(player.level());
            helper.assertTrue(player.isDeadOrDying(), "the player did not die");
            helper.assertFalse(player.entityTags().contains(UncountedDeaths.MARK), "the death that counts left the mark on");
            helper.assertTrue(orbsNear(helper, at) > 0, "the death that counts dropped no XP");

            ServerPlayer back = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(back.experienceLevel, 0, "XP level after the respawn");
            helper.assertValueEqual(back.getScore(), 0, "score after the respawn");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
            discardOrbsNear(helper, at);
        }
        helper.succeed();
    }

    // The same away: /yolt kill of a saved player who carries a stray mark takes it off the save, so the respawn after
    // their rejoin gives back no score. All in one tick, and the player leaves before the kick comes.
    @GameTest
    public void offlineCountedKillDropsStrayMark(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "AwayMarked", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        GameProfile profile = player.getGameProfile();
        UUID uuid = player.getUUID();
        String name = profile.name();
        BlockPos at = player.blockPosition();
        try {
            player.setScore(3);
            player.addTag(UncountedDeaths.MARK);
            GraveDeathGameTests.respawnBesideTest(helper, player);
            TestPlayers.leave(player);
            helper.assertValueEqual(SkinGameTests.console(server, "yolt kill " + name), List.of("Killed " + name + "."), "command output");
            CompoundTag saved = OfflinePlayerData.load(server, player.nameAndId()).orElseThrow();
            helper.assertFalse(saved.read("Tags", Codec.STRING.listOf()).orElse(List.of()).contains(UncountedDeaths.MARK),
                    "the save kept the mark");

            ServerPlayer back = TestPlayers.rejoin(helper, profile, GameType.SURVIVAL, new BlockPos(1, 1, 1));
            helper.assertTrue(back.isDeadOrDying(), "the player did not come back dead");
            ServerPlayer respawned = TestPlayers.respawn(back, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(respawned.getScore(), 0, "score after the respawn");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
            discardOrbsNear(helper, at);
        }
        helper.succeed();
    }

    // Adventure is a survival mode to the lockout: only creative and spectator deaths are let off. The death counts like
    // any other: recorded, locking the player out, the items in the grave and no mark left. All in one tick, and the
    // player leaves before the kick comes.
    @GameTest
    public void adventureDeathCountsAndLocksOut(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "Adventurer", GameType.ADVENTURE, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        BlockPos at = player.blockPosition();
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 2));
            TestPlayers.markLoaded(player);
            player.kill(player.level());
            helper.assertTrue(player.isDeadOrDying(), "the adventure player did not die");
            helper.assertTrue(DeathLockout.newestDeath(uuid) != null, "the adventure death was not recorded");
            helper.assertTrue(refusedForLockout(DeathLockout.refusal(uuid, "Test")), "the adventure death did not lock the player out");
            helper.assertValueEqual(GraveAsserts.countInGraves(server, uuid, Items.DIAMOND), 2, "diamonds in the graves");
            helper.assertFalse(player.entityTags().contains(UncountedDeaths.MARK), "the adventure death was marked as not counting");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
            discardOrbsNear(helper, at);
        }
        helper.succeed();
    }

    // With keepInventory on, vanilla hands the items and XP back itself, and a death that doesn't count must not hand
    // them over a second time or drop a copy. The rule goes back in the same tick, after the respawn that reads it.
    @GameTest
    public void creativeDeathWithKeepInventoryHandsBackOnce(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = TestPlayers.join(helper, "KeptCreative", GameType.CREATIVE, new BlockPos(1, 1, 1));
        UUID uuid = player.getUUID();
        BlockPos at = player.blockPosition();
        boolean keepBefore = server.getGameRules().get(GameRules.KEEP_INVENTORY);
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            player.giveExperienceLevels(10);
            GraveDeathGameTests.respawnBesideTest(helper, player);
            server.getGameRules().set(GameRules.KEEP_INVENTORY, true, server);
            ServerPlayer back;
            try {
                TestPlayers.markLoaded(player);
                player.kill(player.level());
                helper.assertTrue(player.isDeadOrDying(), "the creative player did not die");
                back = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            } finally {
                server.getGameRules().set(GameRules.KEEP_INVENTORY, keepBefore, server);
            }
            helper.assertValueEqual(back.getInventory().countItem(Items.DIAMOND), 3, "diamonds after the respawn");
            helper.assertValueEqual(back.experienceLevel, 10, "XP level after the respawn");
            helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, Items.DIAMOND, at, 3.0), 0, "diamonds dropped");
            helper.assertTrue(BodyTestKit.gravesOf(helper, uuid).isEmpty(), "the creative death made a grave");
            helper.assertFalse(back.entityTags().contains(UncountedDeaths.MARK), "the respawned player still has the death's mark");
        } finally {
            server.getGameRules().set(GameRules.KEEP_INVENTORY, keepBefore, server);
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
        }
        helper.succeed();
    }

    // The game mode at the moment of death decides, not the one at the respawn: an op who sets a dead creative player to
    // survival still sees them handed everything back, and a dead survival player set to creative gets nothing back and
    // stays locked out. All in one tick, and both leave before the kick comes.
    @GameTest
    public void gameModeChangedBeforeRespawnStillHandsBack(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer creative = TestPlayers.join(helper, "WasCreative", GameType.CREATIVE, new BlockPos(1, 1, 1));
        ServerPlayer survival = TestPlayers.join(helper, "WasSurvival", GameType.SURVIVAL, new BlockPos(5, 1, 5));
        BlockPos survivalAt = survival.blockPosition();
        try {
            creative.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            creative.giveExperienceLevels(10);
            creative.setScore(5);
            survival.getInventory().add(new ItemStack(Items.DIAMOND, 2));
            survival.giveExperienceLevels(4);
            for (ServerPlayer dying : List.of(creative, survival)) {
                GraveDeathGameTests.respawnBesideTest(helper, dying);
                TestPlayers.markLoaded(dying);
                dying.kill(dying.level());
                helper.assertTrue(dying.isDeadOrDying(), dying.nameAndId().name() + " did not die");
            }
            creative.setGameMode(GameType.SURVIVAL);
            survival.setGameMode(GameType.CREATIVE);

            ServerPlayer creativeBack = TestPlayers.respawn(creative, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(creativeBack.getInventory().countItem(Items.DIAMOND), 3, "diamonds after the creative death");
            helper.assertValueEqual(creativeBack.experienceLevel, 10, "XP level after the creative death");
            helper.assertValueEqual(creativeBack.getScore(), 5, "score after the creative death");
            helper.assertTrue(DeathLockout.newestDeath(creative.getUUID()) == null, "the creative death was recorded");

            ServerPlayer survivalBack = TestPlayers.respawn(survival, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(survivalBack.getInventory().countItem(Items.DIAMOND), 0, "diamonds after the survival death");
            helper.assertValueEqual(survivalBack.experienceLevel, 0, "XP level after the survival death");
            helper.assertValueEqual(GraveAsserts.countInGraves(server, survival.getUUID(), Items.DIAMOND), 2,
                    "diamonds in the survival player's graves");
            helper.assertTrue(refusedForLockout(DeathLockout.refusal(survival.getUUID(), "Test")),
                    "the survival death no longer locks the player out");
        } finally {
            leaveIfOnline(creative);
            leaveIfOnline(survival);
            BodyTestKit.removeGraves(helper, creative.getUUID());
            BodyTestKit.removeGraves(helper, survival.getUUID());
            discardOrbsNear(helper, survivalAt);
        }
        helper.succeed();
    }

    // The mark is saved with the player, so one who leaves on the death screen and comes back is still owed their
    // things, and gets them at the respawn. All in one tick.
    @GameTest
    public void uncountedMarkSurvivesARejoinBeforeRespawn(GameTestHelper helper) {
        ServerPlayer player = TestPlayers.join(helper, "LeftDead", GameType.CREATIVE, new BlockPos(1, 1, 1));
        GameProfile profile = player.getGameProfile();
        UUID uuid = player.getUUID();
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 4));
            player.giveExperienceLevels(6);
            player.setScore(2);
            GraveDeathGameTests.respawnBesideTest(helper, player);
            TestPlayers.markLoaded(player);
            player.kill(player.level());
            helper.assertTrue(player.isDeadOrDying(), "the creative player did not die");
            helper.assertTrue(player.entityTags().contains(UncountedDeaths.MARK), "the death left no mark");
            TestPlayers.leave(player);

            ServerPlayer back = TestPlayers.rejoin(helper, profile, GameType.CREATIVE, new BlockPos(1, 1, 1));
            helper.assertTrue(back.isDeadOrDying(), "the player did not come back dead");
            helper.assertTrue(back.entityTags().contains(UncountedDeaths.MARK), "the rejoin lost the mark");
            ServerPlayer respawned = TestPlayers.respawn(back, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(respawned.getInventory().countItem(Items.DIAMOND), 4, "diamonds after the respawn");
            helper.assertValueEqual(respawned.experienceLevel, 6, "XP level after the respawn");
            helper.assertValueEqual(respawned.getScore(), 2, "score after the respawn");
            helper.assertFalse(respawned.entityTags().contains(UncountedDeaths.MARK), "the respawned player still has the mark");
        } finally {
            leaveIfOnline(player);
            BodyTestKit.removeGraves(helper, uuid);
        }
        helper.succeed();
    }

    // /yolt unkill reaches the store with the lockout off, so a death an admin undoes then doesn't come back to keep the
    // player out once the switch is on again. The switch goes back in this tick.
    @GameTest
    public void unkillWhileLockoutOffLetsThemInOnceItIsBackOn(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        String name = CommandGameTests.uniqueName("OffUnkill");
        UUID id = server.services().nameToIdCache().get(name).orElseThrow().id();
        YoltConfig.DeathLockoutSection lockout = Settings.get().deathLockout;
        boolean before = lockout.enabled;
        try {
            DeathLockout.recordDeath(id, name);
            helper.assertTrue(refusedForLockout(DeathLockout.refusal(id, name)), "the death did not lock " + name + " out");
            lockout.enabled = false;
            helper.assertValueEqual(CommandGameTests.run(server, "yolt unkill " + name), List.of("Revived " + name + "."),
                    "the unkill with the lockout off");
            lockout.enabled = true;
            helper.assertTrue(DeathLockout.refusal(id, name) == null, name + " is locked out again once the lockout is back on");
        } finally {
            lockout.enabled = before;
            DeathLockout.revive(id, name, "console");
        }
        helper.succeed();
    }

    // The death message is turned into text on the server, in English, whatever language the player's client reports:
    // the refusal is read by the same player in a later session, perhaps in another language. Graves are off for the
    // death, which carries nothing, and back in the same tick.
    @GameTest
    public void deathMessageIsEnglishWhateverTheClientLanguage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = TestPlayers.join(helper, "Deutsch", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        String name = player.nameAndId().name();
        Zombie zombie = helper.spawnWithNoFreeWill(EntityTypes.ZOMBIE, new BlockPos(3, 1, 3));
        YoltConfig.GravesSection graves = Settings.get().graves;
        boolean gravesBefore = graves.enabled;
        try {
            ClientInformation english = ClientInformation.createDefault();
            player.updateOptions(new ClientInformation("de_de", english.viewDistance(), english.chatVisibility(),
                    english.chatColors(), english.modelCustomisation(), english.mainHand(), english.textFilteringEnabled(),
                    english.allowsListing(), english.particleStatus()));
            helper.assertValueEqual(player.clientInformation().language(), "de_de", "the client's language");
            zombie.setCustomName(Component.literal("Slayer"));
            TestPlayers.markLoaded(player);
            graves.enabled = false;
            try {
                player.hurtServer(level, level.damageSources().mobAttack(zombie), Float.MAX_VALUE);
            } finally {
                graves.enabled = gravesBefore;
            }
            helper.assertTrue(player.isDeadOrDying(), "the zombie did not kill the player");
            DeathLog death = DeathLockout.newestDeath(player.getUUID());
            helper.assertTrue(death != null, "the death was not recorded");
            helper.assertValueEqual(death.deathMessage(), name + " was slain by Slayer", "the stored death message");
        } finally {
            graves.enabled = gravesBefore;
            zombie.discard();
            leaveIfOnline(player);
        }
        helper.succeed();
    }

    // One hit of the void's, as a player below the world takes it each tick; no cooldown left from the hit before
    private static void hitByVoid(ServerLevel level, ServerPlayer player) {
        player.damageCooldownTime = 0;
        player.hurtServer(level, level.damageSources().fellOutOfWorld(), 4.0F);
    }

    // A death store of the test's own, swapped in until it is closed, so the rows it holds are the test's. Within one
    // tick, since a death another test records meanwhile would land in it.
    static final class OwnStore implements AutoCloseable {
        private final Path dir;
        private final Path file;
        private final DeathStore store;
        private final DeathStore real;

        OwnStore() throws IOException {
            dir = Files.createTempDirectory("yolt-own-deaths");
            file = dir.resolve("deaths.db");
            store = DeathStore.open(file);
            real = DeathLockout.swapStoreForTesting(store);
        }

        DeathStore store() {
            return store;
        }

        String url() {
            return "jdbc:sqlite:" + file.toAbsolutePath();
        }

        // The player's rows, oldest first, as "message | days"
        List<String> rows(UUID uuid) throws SQLException {
            List<String> rows = new ArrayList<>();
            try (Connection connection = DriverManager.getConnection(url());
                 PreparedStatement query = connection.prepareStatement(
                         "SELECT death_message, cooldown_days FROM death_logs WHERE uuid = ? ORDER BY ROWID")) {
                query.setString(1, uuid.toString());
                try (ResultSet result = query.executeQuery()) {
                    while (result.next()) {
                        rows.add(result.getString(1) + " | " + result.getInt(2));
                    }
                }
            }
            return rows;
        }

        // Closing a store twice does nothing, so a test may close it early to make every query fail
        @Override
        public void close() throws IOException {
            DeathLockout.swapStoreForTesting(real);
            store.close();
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    // XP orbs near an absolute position
    private static int orbsNear(GameTestHelper helper, BlockPos absolutePos) {
        return helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, new AABB(absolutePos).inflate(3.0), Entity::isAlive).size();
    }

    // A death that counts drops its XP, which would sit in another test's way
    private static void discardOrbsNear(GameTestHelper helper, BlockPos absolutePos) {
        helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, new AABB(absolutePos).inflate(3.0), Entity::isAlive)
                .forEach(Entity::discard);
    }

    // Graves are off for the death and back on in the same tick: these players carry nothing, and the tests are
    // about the kick
    private static void killWithoutGrave(GameTestHelper helper, ServerPlayer player) {
        TestPlayers.markLoaded(player);
        YoltConfig.GravesSection graves = Settings.get().graves;
        boolean before = graves.enabled;
        graves.enabled = false;
        try {
            player.kill(player.level());
        } finally {
            graves.enabled = before;
        }
        helper.assertTrue(player.isDeadOrDying(), "the player did not die");
    }

    // A server running behind still runs queued tasks within 4 ticks. The death row must be there with no time left,
    // so the player stayed because of it, not because nothing was recorded.
    private static void assertStillOnlineLater(GameTestHelper helper, ServerPlayer player) {
        MinecraftServer server = helper.getLevel().getServer();
        helper.runAfterDelay(5, () -> {
            try {
                helper.assertTrue(server.getPlayerList().getPlayer(player.getUUID()) == player, "the dead player was kicked");
                helper.assertValueEqual(DeathLockout.revive(player.getUUID(), "Test", "console"), DeathLockout.ReviveResult.ALREADY_ENDED,
                        "revive of the death row");
            } finally {
                leaveIfOnline(player);
            }
            helper.succeed();
        });
    }

    private static void leaveIfOnline(ServerPlayer player) {
        ServerPlayer online = player.level().getServer().getPlayerList().getPlayer(player.getUUID());
        if (online != null) {
            TestPlayers.leave(online);
        }
    }

    static String disconnectReason(ServerPlayer player) {
        for (Packet<?> packet : TestPlayers.sentPackets(player)) {
            if (packet instanceof ClientboundDisconnectPacket disconnect) {
                return disconnect.reason().getString();
            }
        }
        return "(no disconnect packet)";
    }

    private static boolean canLogin(GameTestHelper helper, UUID uuid) {
        return loginRefusal(helper.getLevel().getServer(), new NameAndId(uuid, "Ghost")) == null;
    }

    static Component loginRefusal(MinecraftServer server, NameAndId who) {
        return server.getPlayerList().canPlayerLogin(ADDRESS, who);
    }

    // The same check on an online-mode server, where only the account's owner can log in under its name. The test
    // server is in offline mode, so the switch goes back in the same call.
    static Component onlineLoginRefusal(MinecraftServer server, NameAndId who) {
        boolean before = server.usesAuthentication();
        server.setUsesAuthentication(true);
        try {
            return loginRefusal(server, who);
        } finally {
            server.setUsesAuthentication(before);
        }
    }

    // The translation key of one of vanilla's refusals, or the text of any other
    static String refusalKey(Component refusal) {
        if (refusal != null && refusal.getContents() instanceof TranslatableContents translatable) {
            return translatable.getKey();
        }
        return refusal == null ? "(let in)" : refusal.getString();
    }

    // Our refusal, not vanilla's (server full, banned, whitelist)
    static boolean refusedForLockout(Component refusal) {
        return refusal != null && refusal.getString().startsWith("You died");
    }

    // What a locked-out player is told, or "" when they may join
    static String refusalText(UUID uuid) {
        Component refusal = DeathLockout.refusal(uuid, "Test");
        return refusal == null ? "" : refusal.getString();
    }
}
