package bobbynooby.dev.coords;

import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;

/**
 * What the rules shift positions by for one client: the frame's offset for a spot in the frame's own dimension, and for a
 * spot in any other dimension that dimension's away amount. A spot elsewhere has no place in the frame, and the frame's
 * offset is easy to learn (the End's always is), so it would give the spot away.
 */
public record Frame(Offset offset, @Nullable ResourceKey<Level> dimension, Function<ResourceKey<Level>, Offset> away) {
    public static final Frame NONE = new Frame(Offset.ZERO, null, target -> Offset.ZERO);
    // Level.OVERWORLD, made here so a frame never loads Level, which needs the game's registries set up first
    private static final ResourceKey<Level> OVERWORLD =
            ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace("overworld"));

    /** Nothing moves: no frame shifts anything, in any dimension. */
    public boolean isZero() {
        return offset.isZero();
    }

    /** What a spot in this dimension is shifted by. */
    public Offset offsetIn(ResourceKey<Level> target) {
        return offset.isZero() || target.equals(dimension) ? offset : away.apply(target);
    }

    public GlobalPos shift(GlobalPos pos) {
        return offsetIn(pos.dimension()).shift(pos);
    }

    /**
     * The frame what an item holds is shifted in. A spot inside an item names no dimension and goes wherever the item is
     * carried, so it is shown as in the Overworld: by this frame's offset there, and anywhere else by the Overworld's away
     * amount, never by an offset the client can learn where it stands. A spot that names its dimension, such as a
     * lodestone compass's target, keeps that dimension's amount.
     */
    public Frame forItems() {
        if (isZero() || OVERWORLD.equals(dimension)) {
            return this;
        }
        return new Frame(offsetIn(OVERWORLD), OVERWORLD, this::offsetIn);
    }

    /** The frame that takes the shift off again, for what the client sends back. */
    public Frame negate() {
        return new Frame(offset.negate(), dimension, target -> away.apply(target).negate());
    }
}
