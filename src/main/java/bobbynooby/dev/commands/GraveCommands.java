package bobbynooby.dev.commands;

import bobbynooby.dev.core.Yolt;
import bobbynooby.dev.graves.Grave;
import bobbynooby.dev.graves.GraveItems;
import bobbynooby.dev.graves.GraveStore;
import bobbynooby.dev.graves.Graves;
import bobbynooby.dev.lockout.DeathLockout;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** /yolt grave list, remove and purge. */
final class GraveCommands {
    private static final long DAY = Duration.ofDays(1).toMillis();

    private GraveCommands() {}

    static void register(LiteralArgumentBuilder<CommandSourceStack> yolt) {
        yolt.then(Commands.literal("grave")
                .requires(YoltCommands.GAMEMASTER)
                .then(Commands.literal("list")
                        .executes(c -> graveList(c.getSource()))
                        .then(Commands.argument("player", StringArgumentType.string())
                                .executes(c -> graveList(c.getSource(), StringArgumentType.getString(c, "player")))))
                .then(Commands.literal("remove")
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(c -> graveRemove(c.getSource(), BlockPosArgument.getLoadedBlockPos(c, "pos")))))
                // Without confirm it only says what would go
                .then(Commands.literal("purge")
                        .then(Commands.argument("days", IntegerArgumentType.integer(0))
                                .executes(c -> gravePurge(c.getSource(), IntegerArgumentType.getInteger(c, "days"), false))
                                .then(Commands.literal("confirm")
                                        .executes(c -> gravePurge(c.getSource(), IntegerArgumentType.getInteger(c, "days"), true))))));
    }

    private static int graveList(CommandSourceStack source) {
        Collection<Grave> graves = GraveStore.get(source.getServer()).all();
        if (graves.isEmpty()) {
            // An empty list is still an answer, so the command succeeded
            return YoltCommands.done(source, "No graves.");
        }
        YoltCommands.reply(source, count(graves.size(), "grave") + ":");
        return listEach(source, graves);
    }

    // By the name each grave's owner died under, not by a player lookup, so the owner needn't be online or known anywhere
    // else. Any case: an offline-mode server gives "Steve" and "steve" different ids, and both show.
    private static int graveList(CommandSourceStack source, String name) {
        List<Grave> graves = GraveStore.get(source.getServer()).all().stream()
                .filter(grave -> grave.ownerName().equalsIgnoreCase(name))
                .toList();
        if (graves.isEmpty()) {
            return YoltCommands.done(source, name + " has no graves.");
        }
        YoltCommands.reply(source, name + " has " + count(graves.size(), "grave") + ":");
        return listEach(source, graves);
    }

    private static int listEach(CommandSourceStack source, Collection<Grave> graves) {
        long now = System.currentTimeMillis();
        for (Grave grave : graves) {
            BlockPos pos = grave.pos();
            YoltCommands.reply(source, grave.ownerName() + " " + grave.dimension().identifier() + " " + pos.getX() + " " + pos.getY()
                    + " " + pos.getZ() + ", " + count(ageDays(grave, now), "day") + " old, " + count(grave.items().size(), "stack"));
        }
        return graves.size();
    }

    // Whole days, rounded down. A grave dated ahead of the clock, as after the clock was set back, is 0 days old.
    private static long ageDays(Grave grave, long now) {
        return Math.max(0, now - grave.createdAt()) / DAY;
    }

    // "1 stack", "3 stacks"
    private static String count(long amount, String noun) {
        return amount + " " + (amount == 1 ? noun : noun + "s");
    }

    private static int graveRemove(CommandSourceStack source, BlockPos pos) {
        MinecraftServer server = source.getServer();
        Optional<Grave> grave = GraveStore.get(server).at(source.getLevel().dimension(), pos);
        if (grave.isEmpty()) {
            return YoltCommands.fail(source, "No grave at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + ".");
        }
        String owner = grave.get().ownerName();
        return switch (Graves.removeAndDrop(server, grave.get())) {
            case Graves.Removal.DimensionNotLoaded ignored ->
                    YoltCommands.fail(source, "Could not remove " + owner + "'s grave: its dimension is not loaded.");
            case Graves.Removal.NoSafeSpot ignored -> YoltCommands.fail(source,
                    "Could not remove " + owner + "'s grave: there is nowhere near it to drop its items safely.");
            case Graves.Removal.Dropped dropped -> {
                String stacks = dropped.stacks() == 1 ? "1 stack" : dropped.stacks() + " stacks";
                Yolt.LOGGER.info("{} removed {}'s grave at {} {} and dropped {}", source.getTextName(), owner,
                        source.getLevel().dimension().identifier(), pos, stacks);
                yield YoltCommands.done(source, "Removed " + owner + "'s grave and dropped " + stacks + ".");
            }
        };
    }

    /**
     * Deletes every grave older than the days given, items and head too, or with confirmed false only says which would
     * go. A grave whose owner is locked out stays, so does one holding a locked-out player's grave head or revive paper,
     * and so does one in a dimension that isn't loaded, and the reply names each. When the death log can't tell whether
     * any of those players is locked out, nothing changes. The grave file is saved once, at the end.
     */
    private static int gravePurge(CommandSourceStack source, int days, boolean confirmed) {
        MinecraftServer server = source.getServer();
        long cutoff = System.currentTimeMillis() - days * DAY;
        List<Grave> going = new ArrayList<>();
        List<Grave> lockedOut = new ArrayList<>();
        // Each grave that holds another locked-out player's way back, with whose
        Map<Grave, List<String>> holding = new LinkedHashMap<>();
        List<Grave> notLoaded = new ArrayList<>();
        // Asked once per player, since each ask reads the death log
        Map<UUID, DeathLockout.LockoutStatus> statuses = new HashMap<>();
        // Every grave is sorted before any goes, so a purge that has to stop part way has changed nothing
        for (Grave grave : GraveStore.get(server).all()) {
            if (grave.createdAt() >= cutoff) {
                continue;
            }
            // A grave head, the owner's own or a looted one, is what a revive paper is crafted from, so a guess could
            // delete someone's way back. The players whose heads and papers it holds are asked first, then its owner.
            List<String> heldOut = new ArrayList<>();
            for (Map.Entry<UUID, String> player : GraveItems.playersIn(grave.items()).entrySet()) {
                DeathLockout.LockoutStatus status = statuses.computeIfAbsent(player.getKey(),
                        id -> DeathLockout.lockoutStatus(id, player.getValue()));
                if (status == DeathLockout.LockoutStatus.UNKNOWN) {
                    return refuseUnknown(source);
                }
                if (status == DeathLockout.LockoutStatus.LOCKED_OUT && !player.getKey().equals(grave.owner())) {
                    heldOut.add(player.getValue());
                }
            }
            switch (statuses.computeIfAbsent(grave.owner(), owner -> DeathLockout.lockoutStatus(owner, grave.ownerName()))) {
                case UNKNOWN -> {
                    return refuseUnknown(source);
                }
                case LOCKED_OUT -> lockedOut.add(grave);
                case NOT_LOCKED_OUT -> {
                    if (!heldOut.isEmpty()) {
                        holding.put(grave, heldOut);
                    } else if (server.getLevel(grave.dimension()) == null) {
                        notLoaded.add(grave);
                    } else {
                        going.add(grave);
                    }
                }
            }
        }
        if (confirmed && !going.isEmpty()) {
            try {
                for (Grave grave : going) {
                    // Loaded, as checked above
                    Graves.delete(Objects.requireNonNull(server.getLevel(grave.dimension())), grave);
                    Yolt.LOGGER.info("{} purged {}'s grave at {} {} and deleted {}", source.getTextName(), grave.ownerName(),
                            grave.dimension().identifier(), grave.pos(), count(grave.items().size(), "stack"));
                }
            } finally {
                // Also after a failure part way, so what went is saved
                saveAfterPurge(server);
            }
        }
        YoltCommands.reply(source, purgeReply(days, confirmed, going, lockedOut, holding, notLoaded));
        // Nothing to purge is still an answer, so the command succeeded
        return Math.max(1, going.size());
    }

    private static int refuseUnknown(CommandSourceStack source) {
        return YoltCommands.fail(source,
                "Could not purge graves: the death log can't be read to tell who is locked out; see the server log.");
    }

    private static String purgeReply(int days, boolean confirmed, List<Grave> going, List<Grave> lockedOut,
                                     Map<Grave, List<String>> holding, List<Grave> notLoaded) {
        String older = " older than " + count(days, "day");
        StringBuilder reply = new StringBuilder();
        if (going.isEmpty()) {
            reply.append("No grave").append(older).append(confirmed ? " was deleted." : " would be deleted.");
        } else {
            String graves = count(going.size(), "grave") + older;
            String items = going.size() == 1 ? " with its items: " : " with their items: ";
            reply.append(confirmed ? "Deleted " + graves + items : graves + " would be deleted" + items)
                    .append(names(going, Grave::ownerName)).append(".");
        }
        if (!lockedOut.isEmpty()) {
            reply.append(" ").append(count(lockedOut.size(), "grave")).append(lockedOut.size() == 1 ? " stays" : " stay")
                    .append(" because the owner is locked out: ").append(names(lockedOut, Grave::ownerName)).append(".");
        }
        if (!holding.isEmpty()) {
            reply.append(" ").append(count(holding.size(), "grave"))
                    .append(holding.size() == 1 ? " stays because it holds" : " stay because they hold")
                    .append(" a locked-out player's grave head or revive paper: ")
                    .append(names(List.copyOf(holding.keySet()),
                            grave -> grave.ownerName() + " (" + String.join(", ", holding.get(grave)) + ")"))
                    .append(".");
        }
        if (!notLoaded.isEmpty()) {
            reply.append(" ").append(count(notLoaded.size(), "grave")).append(notLoaded.size() == 1 ? " is" : " are")
                    .append(" skipped because the dimension is not loaded: ")
                    .append(names(notLoaded, grave -> grave.ownerName() + " in " + grave.dimension().identifier())).append(".");
        }
        if (!confirmed && !going.isEmpty()) {
            reply.append(" Add confirm to the command to do it.");
        }
        return reply.toString();
    }

    // Each name once, in the order of the graves, and only the first ten
    private static String names(List<Grave> graves, Function<Grave, String> name) {
        return BorderCommands.listed(List.copyOf(graves.stream().map(name).collect(Collectors.toCollection(LinkedHashSet::new))));
    }

    // What was deleted stays deleted either way; a failed write leaves it for the world's next save
    private static void saveAfterPurge(MinecraftServer server) {
        try {
            GraveStore.get(server).saveNow(server);
        } catch (RuntimeException e) {
            Yolt.LOGGER.error("Could not save the grave file after a purge, so it is saved with the world", e);
        }
    }
}
