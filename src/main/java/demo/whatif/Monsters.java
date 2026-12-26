package demo.whatif;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * What monsters do in a game: everybody plays rock, paper, scissors with somebody, and luck decides. Economists call it the "yard sale" model: nobody cheats,
 * and still nearly everything ends up with a few, unless a law works against it. Clock: 0 game, 1 is 1 if there is something to do, 2 who meets whom, 3 the highest bit of that.
 */
final class Monsters {

    static final int BINS = 160;
    private static final float STAKE = 0.18f; // of what the one with less of the two has

    static float chance(int monster, int game) {
        int h = monster * 747796405 + game * 277803737;
        h = (h ^ (h >>> 15)) * 739982445;
        h = (h ^ (h >>> 12)) * 695872825;
        h = h ^ (h >>> 15);
        return (h & 0xFFFFFF) * (1f / 16777216f);
    }

    /** One thread for two monsters. */
    static void trade(KernelContext gpu, FloatArray jars, IntArray clock, int monsters) {
        int id = gpu.globalIdx;
        if (id < monsters / 2 && clock.get(1) == 1) {
            int bit = clock.get(3);
            int low = id & ((1 << bit) - 1);
            int one = ((id >> bit) << (bit + 1)) | low;
            int other = one ^ clock.get(2);
            float a = jars.get(one);
            float b = jars.get(other);
            float stake = STAKE * TornadoMath.min(a, b);
            if (chance(one, clock.get(0)) < 0.5f) {
                stake = -stake;
            }
            jars.set(one, a + stake);
            jars.set(other, b - stake);
        }
    }

    /** Adds pairs of numbers, a few for each thread. */
    static void add(KernelContext gpu, FloatArray from, FloatArray to, IntArray clock, int count, int some) {
        int id = gpu.globalIdx;
        if (id < count / some && clock.get(1) == 1) {
            float a = 0f;
            float b = 0f;
            for (int i = id * some; i < (id + 1) * some; i++) {
                a += from.get(2 * i);
                b += from.get(2 * i + 1);
            }
            to.set(2 * id, a);
            to.set(2 * id + 1, b);
        }
    }

    static void empty(KernelContext gpu, IntArray counts, int size) {
        int id = gpu.globalIdx;
        if (id < size) {
            counts.set(id, 0);
        }
    }

    /** How many monsters have how much, in steps of a quarter of a doubling. */
    static void measure(KernelContext gpu, FloatArray jars, IntArray counts, int monsters) {
        int id = gpu.globalIdx;
        if (id < monsters) {
            float w = TornadoMath.max(jars.get(id), 1.0e-6f);
            int bin = (int) ((TornadoMath.log(w) * 1.442695f + 14f) * 4f);
            gpu.atomicAdd(counts, TornadoMath.max(0, TornadoMath.min(BINS - 1, bin)), 1);
        }
    }

    private Monsters() {
    }
}
