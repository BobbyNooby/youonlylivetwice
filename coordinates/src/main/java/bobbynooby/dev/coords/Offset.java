package bobbynooby.dev.coords;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.random.RandomGenerator;

/**
 * The shift a player's client sees on X and Z: client = real + offset. Y is never shifted. Both values are whole chunks,
 * so chunk contents stay where they are inside their chunk, and stay under a million blocks, so a host's north compass
 * target keeps inside the world's edge.
 */
public record Offset(int x, int z) {
    public static final int LIMIT = 999_984;
    public static final Offset ZERO = new Offset(0, 0);
    /** How far from 0, 0 a stretch's start is shown on each axis: in whole chunks, the blocks from -100,000 to 99,999. */
    public static final int START_REACH = 100_000;
    private static final int START_CHUNKS = START_REACH / 16;
    // Every shifted X and Z lands on this grid, 2^-27 of a block. A double far from 0 has coarser steps than one near
    // it, so a real position shifted to near 0 as it is would keep the steps of where it really was, and its unused low
    // bits would tell how far out that is. The grid is the step at the world's edge, so no position anywhere is finer.
    private static final double GRID = 0x1.0p27;

    public Offset {
        if (!fits(x) || !fits(z)) {
            throw new IllegalArgumentException("Offset (" + x + ", " + z + ") is not whole chunks within " + LIMIT);
        }
    }

    // Not Math.abs, which is negative for Integer.MIN_VALUE
    private static boolean fits(int value) {
        return value % 16 == 0 && value >= -LIMIT && value <= LIMIT;
    }

    /**
     * The offset for a stretch that starts at this real spot. The client chunk it is shown in is picked on each axis
     * from the chunks within START_REACH of 0, 0, all equally likely, without looking at the real spot, so the first
     * position a player sees says nothing about it, and two stretches that start in one real chunk get amounts of their
     * own. Where that chunk is more than LIMIT away, the offset stops at LIMIT, which can only happen from about 900,000
     * blocks out, and always does from about 1,100,000.
     */
    public static Offset start(double realX, double realZ, RandomGenerator random) {
        int x = startAxis(realX, random);
        return new Offset(x, startAxis(realZ, random));
    }

    // In a long, so a far-out spot can't overflow before the clamp
    private static int startAxis(double real, RandomGenerator random) {
        long realChunk = Mth.floor(real) >> 4;
        long shownChunk = random.nextInt(-START_CHUNKS, START_CHUNKS);
        return Math.clamp((shownChunk - realChunk) << 4, -LIMIT, LIMIT);
    }

    public static Offset random(RandomGenerator random) {
        return new Offset(16 * random.nextInt(-LIMIT / 16, LIMIT / 16 + 1), 16 * random.nextInt(-LIMIT / 16, LIMIT / 16 + 1));
    }

    public boolean isZero() {
        return x == 0 && z == 0;
    }

    public Offset negate() {
        return new Offset(-x, -z);
    }

    public BlockPos shift(BlockPos pos) {
        return pos.offset(x, 0, z);
    }

    public Vec3 shift(Vec3 pos) {
        return new Vec3(shiftX(pos.x), pos.y, shiftZ(pos.z));
    }

    public GlobalPos shift(GlobalPos pos) {
        return GlobalPos.of(pos.dimension(), shift(pos.pos()));
    }

    public ChunkPos shift(ChunkPos pos) {
        return new ChunkPos(shiftChunkX(pos.x()), shiftChunkZ(pos.z()));
    }

    public SectionPos shift(SectionPos pos) {
        return SectionPos.of(shiftChunkX(pos.x()), pos.y(), shiftChunkZ(pos.z()));
    }

    public double shiftX(double realX) {
        return onGrid(realX + x);
    }

    public double shiftZ(double realZ) {
        return onGrid(realZ + z);
    }

    // Exact for anything inside the world, where a double's own step is no coarser than the grid's. Past that, and for
    // a value that isn't a number, there is nothing finer to hide.
    private static double onGrid(double value) {
        double scaled = value * GRID;
        return Math.abs(scaled) < 0x1.0p52 ? Math.rint(scaled) / GRID : value;
    }

    public int shiftChunkX(int chunkX) {
        return chunkX + (x >> 4);
    }

    public int shiftChunkZ(int chunkZ) {
        return chunkZ + (z >> 4);
    }

    // The sound packet sends positions as eighths of a block, so whole blocks shift it exactly
    public int shiftFixedX(int eighths) {
        return eighths + 8 * x;
    }

    public int shiftFixedZ(int eighths) {
        return eighths + 8 * z;
    }
}
