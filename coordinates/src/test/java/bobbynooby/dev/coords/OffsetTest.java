package bobbynooby.dev.coords;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// GlobalPos is left to the GameTests: its codec loads Level, whose particles need the registries bootstrapped
class OffsetTest {
    // Real spots a stretch can start at whose start is never cut short by the limit: up to 900,000 blocks out
    private static final double[][] NEAR = {{0.5, 0.5}, {11_207.5, -633.5}, {-0.5, -16.0}, {523_000.25, -77.75},
            {-900_000.0, 899_999.9}, {899_999.9, -900_000.0}};
    // Pick the lowest or the highest chunk a start can be shown in, or chunk 0, on each axis
    private static final RandomGenerator LOWEST = picking((origin, bound) -> origin);
    private static final RandomGenerator HIGHEST = picking((origin, bound) -> bound - 1);
    private static final RandomGenerator CHUNK_ZERO = picking((origin, bound) -> 0);

    // Answers each pick of a whole number in a range by this rule, and nothing else
    private static RandomGenerator picking(IntBinaryOperator pick) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException("only a pick in a range is answered");
            }

            @Override
            public int nextInt(int origin, int bound) {
                return pick.applyAsInt(origin, bound);
            }
        };
    }

    // The client chunk the real spot is shown in on each axis, which is where its stretch starts
    private static int[] startChunk(Offset offset, double realX, double realZ) {
        return new int[] {(Mth.floor(realX) + offset.x()) >> 4, (Mth.floor(realZ) + offset.z()) >> 4};
    }

    private static boolean inRange(int chunk) {
        return chunk * 16 >= -Offset.START_REACH && chunk * 16 + 15 < Offset.START_REACH;
    }

    @Test
    void startShowsTheSpotInAChunkWithin100000BlocksOfZero() {
        Random random = new Random(11);
        for (double[] real : NEAR) {
            for (int i = 0; i < 2_000; i++) {
                Offset offset = Offset.start(real[0], real[1], random);
                int[] chunk = startChunk(offset, real[0], real[1]);
                assertTrue(inRange(chunk[0]) && inRange(chunk[1]), "the start of " + real[0] + ", " + real[1]
                        + " is shown in the chunk " + chunk[0] + ", " + chunk[1] + " by " + offset);
            }
        }
    }

    // Both ends of the range are reached from as far as 900,000 blocks out on either side
    @Test
    void theWholeRangeIsReachedFromUpTo900000BlocksOut() {
        for (double[] real : NEAR) {
            for (RandomGenerator end : List.of(LOWEST, HIGHEST)) {
                Offset offset = Offset.start(real[0], real[1], end);
                int[] chunk = startChunk(offset, real[0], real[1]);
                int expected = end == LOWEST ? -6_250 : 6_249;
                assertEquals(List.of(expected, expected), List.of(chunk[0], chunk[1]), "the start of " + real[0] + ", " + real[1]);
            }
        }
    }

    // The same picks give the same start wherever the stretch really starts, so the start says nothing of the real spot
    @Test
    void theStartIsPickedWithoutTheRealSpot() {
        for (long seed = 0; seed < 50; seed++) {
            Set<List<Integer>> starts = new HashSet<>();
            for (double[] real : NEAR) {
                int[] chunk = startChunk(Offset.start(real[0], real[1], new Random(seed)), real[0], real[1]);
                starts.add(List.of(chunk[0], chunk[1]));
            }
            assertEquals(1, starts.size(), "starts from the seed " + seed + ": " + starts);
        }
    }

    // Two stretches that start in the same real chunk, as at a shared spawn, get amounts of their own
    @Test
    void twoStretchesFromTheSameChunkGetDifferentAmounts() {
        assertNotEquals(Offset.start(11_207.5, -633.5, new Random(1)), Offset.start(11_207.5, -633.5, new Random(2)));
        Random random = new Random(3);
        Set<Offset> amounts = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            amounts.add(Offset.start(11_207.5, -633.5, random));
        }
        assertEquals(1_000, amounts.size(), "different amounts in 1,000 stretches from one chunk");
    }

    // Every chunk of the range is as likely as any other, on each axis: ten equal slices get a tenth of the starts each
    @Test
    void theStartIsSpreadEvenlyOverTheRange() {
        Random random = new Random(5);
        int starts = 250_000;
        int[][] slices = new int[2][10];
        int[] lowest = {Integer.MAX_VALUE, Integer.MAX_VALUE};
        int[] highest = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int i = 0; i < starts; i++) {
            int[] chunk = startChunk(Offset.start(-4_321.5, 98_765.5, random), -4_321.5, 98_765.5);
            for (int axis = 0; axis < 2; axis++) {
                slices[axis][(chunk[axis] + 6_250) / 1_250]++;
                lowest[axis] = Math.min(lowest[axis], chunk[axis]);
                highest[axis] = Math.max(highest[axis], chunk[axis]);
            }
        }
        assertEquals(List.of(-6_250, -6_250), List.of(lowest[0], lowest[1]), "the lowest start chunks");
        assertEquals(List.of(6_249, 6_249), List.of(highest[0], highest[1]), "the highest start chunks");
        for (int axis = 0; axis < 2; axis++) {
            for (int slice = 0; slice < 10; slice++) {
                assertEquals(starts / 10.0, slices[axis][slice], starts / 10.0 * 0.03, "starts in slice " + slice + " of axis " + axis);
            }
        }
    }

    // A spot in chunk -1 is shown one chunk higher than a spot in chunk 0, and keeps its place inside its chunk
    @Test
    void startReadsTheRealChunkRoundingDown() {
        assertEquals(new Offset(16, 16), Offset.start(-0.5, -16.0, CHUNK_ZERO));
        assertEquals(new Offset(0, -16), Offset.start(15.9, 16.0, CHUNK_ZERO));
        assertEquals(new BlockPos(7, 64, 6), Offset.start(11_207.5, -633.5, CHUNK_ZERO).shift(new BlockPos(11_207, 64, -634)));
    }

    // From 1,099,984 blocks out on an axis no chunk of the range can be reached: the amount is the largest there is, as
    // it always was, and the spot is shown 999,984 blocks nearer to 0
    @Test
    void startStopsAtTheLimitFarOut() {
        for (RandomGenerator random : List.of(LOWEST, HIGHEST, new Random(9))) {
            assertEquals(new Offset(-999_984, 999_984), Offset.start(2_000_008.5, -3_000_000.0, random));
            assertEquals(new Offset(-999_984, 999_984), Offset.start(1_099_984.0, -1_099_984.5, random));
            assertEquals(new Offset(999_984, -999_984), Offset.start(-29_999_984.0, 29_999_984.0, random));
        }
    }

    // Between 900,000 and 1,099,984 blocks out only part of the range can be reached: a pick in that part is shown where
    // it was picked, and a pick past it stops at the limit
    @Test
    void startStopsAtTheLimitOnlyForAPickOutOfReach() {
        Offset reached = Offset.start(950_000.5, 0.5, HIGHEST);
        assertEquals(new Offset(-850_016, 99_984), reached);
        assertEquals(List.of(6_249, 6_249), List.of(startChunk(reached, 950_000.5, 0.5)[0], startChunk(reached, 950_000.5, 0.5)[1]));
        assertEquals(new Offset(-999_984, -100_000), Offset.start(950_000.5, 0.5, LOWEST));
    }

    @Test
    void randomStaysOnTheGridUnderTheLimit() {
        Random random = new Random(1);
        boolean[] seen = new boolean[4];
        for (int i = 0; i < 10_000; i++) {
            Offset offset = Offset.random(random);
            assertEquals(0, offset.x() % 16, "x on the grid");
            assertEquals(0, offset.z() % 16, "z on the grid");
            assertTrue(Math.abs(offset.x()) <= 999_984 && Math.abs(offset.z()) <= 999_984, "under the limit: " + offset);
            seen[offset.x() < 0 ? 0 : 1] = true;
            seen[offset.z() < 0 ? 2 : 3] = true;
        }
        assertTrue(seen[0] && seen[1] && seen[2] && seen[3], "both signs on each axis");
    }

    @Test
    void constructorRefusesOffGridAndTooFar() {
        assertThrows(IllegalArgumentException.class, () -> new Offset(8, 0));
        assertThrows(IllegalArgumentException.class, () -> new Offset(0, 1_000_000));
        assertThrows(IllegalArgumentException.class, () -> new Offset(1_000_000, 0));
    }

    // A multiple of 16 whose Math.abs is negative
    @Test
    void constructorRefusesMinValue() {
        assertThrows(IllegalArgumentException.class, () -> new Offset(Integer.MIN_VALUE, 0));
        assertThrows(IllegalArgumentException.class, () -> new Offset(0, Integer.MIN_VALUE));
    }

    @Test
    void shiftAndNegateRoundTrip() {
        Offset offset = new Offset(-4_096, 2_048);
        Offset back = offset.negate();
        BlockPos block = new BlockPos(123, -40, -987);
        assertEquals(block, back.shift(offset.shift(block)));
        assertEquals(-40, offset.shift(block).getY());
        Vec3 vec = new Vec3(12.25, 70.5, -3.75);
        assertEquals(vec, back.shift(offset.shift(vec)));
        assertEquals(70.5, offset.shift(vec).y);
        ChunkPos chunk = new ChunkPos(-7, 31);
        assertEquals(chunk, back.shift(offset.shift(chunk)));
        assertEquals(new ChunkPos(3 - 256, 4 + 128), offset.shift(new ChunkPos(3, 4)));
        SectionPos section = SectionPos.of(5, -2, -9);
        assertEquals(section, back.shift(offset.shift(section)));
        assertEquals(SectionPos.of(5 - 256, -2, -9 + 128), offset.shift(section));
    }

    @Test
    void fixedPointShiftIsExactFarOut() {
        Offset offset = new Offset(-999_984, 999_984);
        assertEquals(8_000_128, offset.shiftFixedX(16_000_000));
        assertEquals(-8_000_128, offset.shiftFixedZ(-16_000_000));
    }

    // Entities get rebuilt through the float constructor, so a packed rotation has to come back as the same byte
    @Test
    void packedRotationsSurviveTheRoundTrip() {
        for (int i = Byte.MIN_VALUE; i <= Byte.MAX_VALUE; i++) {
            byte packed = (byte) i;
            assertEquals(packed, Mth.packDegrees(Mth.unpackDegrees(packed)), "byte " + i);
        }
    }

    // A real position's low bits depend on how far out it is, and adding the offset alone would keep them
    @Test
    void shiftedPositionsDoNotTellHowFarOutTheRealOnesAre() {
        Random random = new Random(7);
        for (int real : new int[] {100, 1_000, 4_000, 250_000, 29_000_000}) {
            Offset offset = Offset.start(real, -real, random);
            for (int i = 0; i < 2_000; i++) {
                double x = offset.shiftX(real + random.nextDouble());
                double z = offset.shiftZ(-real - random.nextDouble());
                assertEquals(0.0, Math.abs(Math.IEEEremainder(x, 0x1.0p-27)), "shifted x " + x + " from near " + real + " is off the grid");
                assertEquals(0.0, Math.abs(Math.IEEEremainder(z, 0x1.0p-27)), "shifted z " + z + " from near " + real + " is off the grid");
            }
        }
    }

    @Test
    void theGridMovesAPositionByLessThanItsStep() {
        Offset offset = new Offset(-992, 2_000);
        double real = 1_000.123456789;
        assertEquals(real - 992, offset.shiftX(real), 0x1.0p-27);
        assertEquals(new Vec3(8.5, 64.25, 2_000.5), offset.shift(new Vec3(1_000.5, 64.25, 0.5)), "halves stay exact");
        assertEquals(1_000.5, offset.negate().shiftX(offset.shiftX(1_000.5)), "there and back");
    }
}
