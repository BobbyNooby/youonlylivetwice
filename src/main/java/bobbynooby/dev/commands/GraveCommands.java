package bobbynooby.dev.commands;

import bobbynooby.dev.core.Yolt;
import bobbynooby.dev.graves.Grave;
import bobbynooby.dev.graves.GraveStore;
import bobbynooby.dev.graves.Graves;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** /yolt grave list and remove. */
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
                                .executes(c -> graveRemove(c.getSource(), BlockPosArgument.getLoadedBlockPos(c, "pos"))))));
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
}
