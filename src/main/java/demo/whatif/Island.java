package demo.whatif;

import java.util.ArrayList;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/** A country that does not exist: an island with mountains, towns, roads and villages, and a home for everybody. The sea is at height 0. */
final class Island {

    static final int SIZE = 1024; // of the map
    static final float HALF = 1.3f; // the map goes from -HALF to HALF
    private static final int TOWNS = 34;

    final FloatArray heights = new FloatArray(SIZE * SIZE);
    final FloatArray homes; // x, height, z

    Island(int monsters) {
        IntStream.range(0, SIZE).parallel().forEach(j -> {
            for (int i = 0; i < SIZE; i++) {
                heights.set(j * SIZE + i, (float) form(at(i), at(j)));
            }
        });
        homes = new FloatArray(3 * monsters);
        settle(monsters);
    }

    private static double at(int i) {
        return ((i + 0.5) / SIZE * 2 - 1) * HALF;
    }

    private static double form(double x, double z) {
        double wx = x + 0.16 * (noise(x * 2.3 + 9, z * 2.3, 5) - 0.5);
        double wz = z + 0.16 * (noise(x * 2.3, z * 2.3 + 7, 5) - 0.5);
        double far = Math.sqrt(wx * wx / 1.18 + wz * wz / 0.52);
        double land = 0.93 - far + 0.62 * (noise(x * 3.1 + 3, z * 3.1 + 1, 6) - 0.5);
        double bay = Math.exp(-((x - 0.18) * (x - 0.18) * 30 + (z - 0.62) * (z - 0.62) * 9));
        land -= 0.55 * bay;
        double plain = 0.10 * land / (0.25 + Math.abs(land));
        double range = Math.exp(-Math.pow((z + 0.16 + 0.22 * Math.sin(x * 2.1 + 0.6)) / 0.27, 2)) * smooth(land * 2.6);
        double ridge = 1 - Math.sqrt(Math.pow(2 * noise(x * 3.4 + 20, z * 3.4 + 4, 7) - 1, 2) + 0.0015);
        double hills = 0.030 * smooth(land * 4) * noise(x * 9, z * 9 + 30, 4);
        return plain * 0.45 + hills + 0.205 * range * ridge * ridge;
    }

    private static double smooth(double t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double noise(double x, double y, int octaves) {
        double sum = 0;
        double all = 0;
        double size = 1;
        for (int o = 0; o < octaves; o++) {
            sum += size * cell(x, y, o);
            all += size;
            size *= 0.5;
            double t = x * 1.6 + y * 1.2; // turned, or the grid would show
            y = y * 1.6 - x * 1.2;
            x = t;
        }
        return sum / all;
    }

    private static double cell(double x, double y, int seed) {
        long ix = (long) Math.floor(x);
        long iy = (long) Math.floor(y);
        double fx = smooth(x - ix);
        double fy = smooth(y - iy);
        return (hash(ix, iy, seed) * (1 - fx) + hash(ix + 1, iy, seed) * fx) * (1 - fy) + (hash(ix, iy + 1, seed) * (1 - fx) + hash(ix + 1, iy + 1, seed) * fx) * fy;
    }

    private static double hash(long x, long y, long seed) {
        long h = x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL + seed * 0x165667B19E3779F9L;
        h = (h ^ (h >>> 31)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return ((h ^ (h >>> 31)) >>> 11) * 0x1.0p-53;
    }

    float height(double x, double z) {
        double u = Math.clamp((x / HALF + 1) / 2 * SIZE - 0.5, 0, SIZE - 1.001);
        double v = Math.clamp((z / HALF + 1) / 2 * SIZE - 0.5, 0, SIZE - 1.001);
        int i = (int) u;
        int j = (int) v;
        double fu = u - i;
        double fv = v - j;
        return (float) ((heights.get(j * SIZE + i) * (1 - fu) + heights.get(j * SIZE + i + 1) * fu) * (1 - fv) + (heights.get((j + 1) * SIZE + i) * (1 - fu) + heights.get((j + 1) * SIZE + i + 1) * fu) * fv);
    }

    private record Town(double x, double z, double size, double turn) {
    }

    private record Road(Town from, Town to, double bend) {
    }

    private void settle(int monsters) {
        var random = new SplittableRandom(11);
        var towns = new ArrayList<Town>();
        for (int tries = 0; towns.size() < TOWNS && tries < 200_000; tries++) {
            double x = random.nextDouble(-1.2, 1.2);
            double z = random.nextDouble(-1, 1);
            float h = height(x, z);
            double steep = Math.abs(height(x + 0.03, z) - h) + Math.abs(height(x, z + 0.03) - h);
            boolean coast = height(x + 0.06, z) < 0 || height(x - 0.06, z) < 0 || height(x, z + 0.06) < 0 || height(x, z - 0.06) < 0;
            double size = Math.pow(towns.size() + 1, -0.75);
            boolean apart = towns.stream().allMatch(t -> Math.hypot(t.x - x, t.z - z) > 0.09 + 0.16 * (Math.sqrt(t.size) + Math.sqrt(size)) * 0.7);
            if (h > 0.006 && h < 0.07 && steep < 0.012 && apart && (coast || random.nextInt(6) == 0) && (!towns.isEmpty() || z > 0.1)) {
                towns.add(new Town(x, z, size, random.nextDouble(Math.PI)));
            }
        }
        double[] upTo = new double[towns.size()];
        double all = 0;
        for (int i = 0; i < upTo.length; i++) {
            upTo[i] = all += towns.get(i).size;
        }
        double total = all;
        var roads = new ArrayList<Road>();
        for (var t : towns) {
            towns.stream().filter(o -> o != t).sorted(java.util.Comparator.comparingDouble(o -> Math.hypot(o.x - t.x, o.z - t.z))).limit(3).forEach(o -> roads.add(new Road(t, o, (hash((long) (t.x * 1e4), (long) (o.x * 1e4), 1) - 0.5) * 0.2)));
        }
        var villages = new double[1400][];
        for (int i = 0; i < villages.length; ) {
            double x = random.nextDouble(-1.25, 1.25);
            double z = random.nextDouble(-1.1, 1.1);
            float h = height(x, z);
            if (h > 0.004 && h < 0.11) {
                villages[i++] = new double[] {x, z, 0.004 + 0.008 * random.nextDouble()};
            }
        }
        int parts = 256;
        IntStream.range(0, parts).parallel().forEach(p -> {
            var r = new SplittableRandom(1000 + p);
            for (int i = (int) ((long) monsters * p / parts); i < (long) monsters * (p + 1) / parts; i++) {
                double x = 0;
                double z = 0;
                float h = -1;
                for (int tries = 0; tries < 60 && (h < 0.0025 || h > 0.17); tries++) {
                    double kind = r.nextDouble();
                    if (kind < 0.78) {
                        int k = java.util.Arrays.binarySearch(upTo, r.nextDouble() * total);
                        var t = towns.get(Math.min(upTo.length - 1, k < 0 ? -k - 1 : k));
                        double reach = 0.078 * Math.sqrt(t.size);
                        double far = reach * Math.pow(-Math.log(1 - r.nextDouble()), 0.72);
                        double angle = r.nextDouble(2 * Math.PI);
                        double u = far * Math.cos(angle);
                        double v = far * Math.sin(angle);
                        if (r.nextDouble() < 0.72) { // houses stand along streets
                            boolean main = r.nextInt(4) == 0;
                            double gap = main ? 0.022 : 0.0055;
                            if (r.nextBoolean()) {
                                u = Math.round(u / gap) * gap;
                            } else {
                                v = Math.round(v / gap) * gap;
                            }
                        }
                        x = t.x + u * Math.cos(t.turn) - v * Math.sin(t.turn);
                        z = t.z + u * Math.sin(t.turn) + v * Math.cos(t.turn);
                    } else if (kind < 0.88) {
                        var road = roads.get(r.nextInt(roads.size()));
                        double s = r.nextDouble();
                        double bend = road.bend * 4 * s * (1 - s) + 0.012 * Math.sin(s * 17 + road.bend * 90);
                        double dx = road.to.x - road.from.x;
                        double dz = road.to.z - road.from.z;
                        x = road.from.x + dx * s - dz * bend + r.nextGaussian() * 0.0008;
                        z = road.from.z + dz * s + dx * bend + r.nextGaussian() * 0.0008;
                    } else {
                        var village = villages[r.nextInt(villages.length)];
                        x = village[0] + r.nextGaussian() * village[2];
                        z = village[1] + r.nextGaussian() * village[2];
                    }
                    h = height(x, z);
                }
                homes.set(3 * i, (float) x);
                homes.set(3 * i + 1, Math.max(h, 0) + 0.0008f);
                homes.set(3 * i + 2, (float) z);
            }
        });
    }
}
