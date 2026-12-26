package demo.whatif;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * The kernels that draw one or two worlds next to each other, by night. Everybody is a light, and who has a lot is a tower into the sky.
 * View: 0 eye, 3 right, 6 up, 9 ahead, 12 focal length, 13 seconds, 14 where the second world begins, 15 middle of the first, 16 middle of the second, 17 light of monsters, 18 height of the middle.
 */
final class Eye {

    static final int VIEW = 19;
    static final int SMALL = 4; // the glow is made at a quarter of the size
    static final int GLOWS = 256; // size of the map with the light on the ground
    private static final int GLOW = 14;
    private static final float FINE = 2048f; // light is added up in whole numbers
    private static final float FAR = 1.0e9f;
    private static final float TOWER = 32f; // whoever has more jars gets a tower of light
    private static final float TOP = 0.30f; // no mountain is higher

    private Eye() {
    }

    /** How bright somebody's light is. */
    static float power(float jars) {
        return jars < 0.004f ? 0f : (jars < 1f ? jars : TornadoMath.min(6f, TornadoMath.exp(0.35f * TornadoMath.log(jars))));
    }

    /** The light that monsters throw on the ground around them. */
    static void ground(KernelContext gpu, FloatArray homes, FloatArray jars, IntArray map, int world, int worlds, int monsters) {
        int id = gpu.globalIdx;
        if (id < monsters && world < worlds) {
            int x = (int) ((homes.get(3 * id) / Island.HALF + 1f) * 0.5f * GLOWS);
            int z = (int) ((homes.get(3 * id + 2) / Island.HALF + 1f) * 0.5f * GLOWS);
            if (x >= 0 && z >= 0 && x < GLOWS && z < GLOWS) {
                gpu.atomicAdd(map, world * GLOWS * GLOWS + z * GLOWS + x, (int) (64f * TornadoMath.min(1.2f, power(jars.get(id)))));
            }
        }
    }

    static void clear(KernelContext gpu, IntArray values, int size) {
        int id = gpu.globalIdx;
        if (id < size) {
            values.set(id, 0);
        }
    }

    /** Spreads it over the hills. */
    static void spread(KernelContext gpu, IntArray map, FloatArray lit, int monsters) {
        int id = gpu.globalIdx;
        if (id < 2 * GLOWS * GLOWS) {
            int world = id / (GLOWS * GLOWS);
            int at = id - world * GLOWS * GLOWS;
            int z = at / GLOWS;
            int x = at - z * GLOWS;
            float sum = 0f;
            for (int dz = -5; dz <= 5; dz++) {
                for (int dx = -5; dx <= 5; dx++) {
                    int px = x + dx;
                    int pz = z + dz;
                    if (px >= 0 && pz >= 0 && px < GLOWS && pz < GLOWS) {
                        sum += map.get(world * GLOWS * GLOWS + pz * GLOWS + px) / (1.5f + dx * dx + dz * dz);
                    }
                }
            }
            lit.set(id, sum * (1f / 64f) * (8388608f / monsters) * 0.00062f);
        }
    }

    static float height(FloatArray heights, float x, float z) {
        float u = (x / Island.HALF + 1f) * 0.5f * Island.SIZE - 0.5f;
        float v = (z / Island.HALF + 1f) * 0.5f * Island.SIZE - 0.5f;
        if (!(u >= 0f && v >= 0f && u < Island.SIZE - 1.01f && v < Island.SIZE - 1.01f)) {
            return -0.2f;
        }
        int i = (int) u;
        int j = (int) v;
        float fu = u - i;
        float fv = v - j;
        int at = j * Island.SIZE + i;
        return (heights.get(at) * (1f - fu) + heights.get(at + 1) * fu) * (1f - fv) + (heights.get(at + Island.SIZE) * (1f - fu) + heights.get(at + Island.SIZE + 1) * fu) * fv;
    }

    static float lit(FloatArray map, int world, float x, float z) {
        float u = (x / Island.HALF + 1f) * 0.5f * GLOWS - 0.5f;
        float v = (z / Island.HALF + 1f) * 0.5f * GLOWS - 0.5f;
        if (!(u >= 0f && v >= 0f && u < GLOWS - 1.01f && v < GLOWS - 1.01f)) {
            return 0f;
        }
        int i = (int) u;
        int j = (int) v;
        float fu = u - i;
        float fv = v - j;
        int at = world * GLOWS * GLOWS + j * GLOWS + i;
        return (map.get(at) * (1f - fu) + map.get(at + 1) * fu) * (1f - fv) + (map.get(at + GLOWS) * (1f - fu) + map.get(at + GLOWS + 1) * fu) * fv;
    }

    static float hash(int x, int y) {
        int h = x * 374761393 + y * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xffff) / 65536f;
    }

    static float noise(float x, float y) {
        int ix = (int) TornadoMath.floor(x);
        int iy = (int) TornadoMath.floor(y);
        float fx = x - ix;
        float fy = y - iy;
        fx = fx * fx * (3f - 2f * fx);
        fy = fy * fy * (3f - 2f * fy);
        return (hash(ix, iy) * (1f - fx) + hash(ix + 1, iy) * fx) * (1f - fy) + (hash(ix, iy + 1) * (1f - fx) + hash(ix + 1, iy + 1) * fx) * fy;
    }

    /** Land, sea and sky under the moon. Keeps how far away each pixel is, so that mountains can hide the lights behind them. */
    static void land(KernelContext gpu, FloatArray heights, FloatArray map, FloatArray view, FloatArray scene, FloatArray depth, int width, int height) {
        int id = gpu.globalIdx;
        if (id < width * height) {
            int py = id / width;
            int px = id - py * width;
            int world = px < view.get(14) ? 0 : 1;
            float sx = (px + 0.5f - view.get(15 + world)) / view.get(12);
            float sy = (view.get(18) - py - 0.5f) / view.get(12);
            float dx = view.get(9) + view.get(3) * sx + view.get(6) * sy;
            float dy = view.get(10) + view.get(4) * sx + view.get(7) * sy;
            float dz = view.get(11) + view.get(5) * sx + view.get(8) * sy;
            float n = 1f / TornadoMath.sqrt(dx * dx + dy * dy + dz * dz);
            dx = dx * n;
            dy = dy * n;
            dz = dz * n;
            float ex = view.get(0);
            float ey = view.get(1);
            float ez = view.get(2);
            float red;
            float green;
            float blue;
            float far = FAR;
            float up = TornadoMath.max(0f, dy);
            float haze = TornadoMath.exp(-up * 7f);
            float skyRed = 0.003f + 0.016f * haze;
            float skyGreen = 0.005f + 0.022f * haze;
            float skyBlue = 0.013f + 0.045f * haze;
            float sea = dy < -0.0001f ? -ey / dy : FAR;
            float t = ey > TOP ? (dy < -0.0001f ? (TOP - ey) / dy : FAR) : 0f;
            float before = t;
            float gapBefore = 1f;
            int going = 1;
            for (int i = 0; i < 170; i++) {
                if (going == 1) {
                    if (t > sea || t > 7f) {
                        going = 0;
                    } else {
                        float gap = ey + dy * t - height(heights, ex + dx * t, ez + dz * t);
                        if (gap < 0f) {
                            far = before + (t - before) * gapBefore / (gapBefore - gap);
                            going = 2;
                        } else {
                            before = t;
                            gapBefore = gap;
                            t += TornadoMath.max(0.0022f, gap * 0.42f);
                        }
                    }
                }
            }
            if (going == 2) {
                float x = ex + dx * far;
                float z = ez + dz * far;
                float h = height(heights, x, z);
                float e = 0.0045f;
                float nx = height(heights, x - e, z) - height(heights, x + e, z);
                float nz = height(heights, x, z - e) - height(heights, x, z + e);
                float ny = 2f * e;
                float m = 1f / TornadoMath.sqrt(nx * nx + ny * ny + nz * nz);
                nx = nx * m;
                ny = ny * m;
                nz = nz * m;
                float moon = TornadoMath.max(0f, -0.62f * nx + 0.55f * ny + 0.56f * nz);
                float grain = noise(x * 90f, z * 90f) * 0.5f + noise(x * 260f, z * 260f) * 0.5f;
                float snow = TornadoMath.max(0f, TornadoMath.min(1f, (h - 0.15f + 0.05f * grain) * 22f)) * TornadoMath.min(1f, TornadoMath.max(0f, (ny - 0.35f) * 3f));
                float rock = TornadoMath.max(0f, TornadoMath.min(1f, (h - 0.055f) * 14f + (0.8f - ny) * 2f));
                float ar = 0.055f + 0.06f * rock + (0.62f - 0.10f * rock) * snow;
                float ag = 0.085f + 0.035f * rock + (0.66f - 0.10f * rock) * snow;
                float ab = 0.060f + 0.075f * rock + (0.78f - 0.10f * rock) * snow;
                float shade = 0.75f + 0.5f * grain;
                float cold = (0.035f + 0.42f * moon) * shade;
                float warm = lit(map, world, x, z) * (0.35f + 0.65f * ny) * shade;
                red = ar * (cold * 0.44f + warm * 1.5f) + warm * 0.020f;
                green = ag * (cold * 0.58f + warm * 0.86f) + warm * 0.010f;
                blue = ab * (cold * 0.92f + warm * 0.40f) + warm * 0.003f;
            } else if (sea < 60f) {
                far = sea;
                float x = ex + dx * sea;
                float z = ez + dz * sea;
                float s = view.get(13);
                float rough = 1f / (1f + sea * 0.35f);
                float w1 = noise(x * 46f + s * 0.55f, z * 78f - s * 0.30f) - 0.5f;
                float w2 = noise(x * 110f - s * 0.80f, z * 190f + s * 0.42f) - 0.5f;
                float wx = (w1 + 0.6f * w2) * 0.13f * rough;
                float wz = (w2 - 0.5f * w1) * 0.17f * rough;
                float flat = 1f / TornadoMath.sqrt(dx * dx + dz * dz + 1.0e-6f);
                float gx = dx * flat + wx * 2.2f;
                float gz = dz * flat + wz * 2.2f;
                float mirror = 0f;
                for (int k = 1; k <= 14; k++) { // the towns behind, drawn long by the waves
                    float q = 0.013f * k * (1f + 0.09f * k);
                    mirror += lit(map, world, x + gx * q, z + gz * q) / (1.6f + 0.42f * k);
                }
                float look = TornadoMath.max(0f, -dy);
                float bounce = 0.03f + 0.97f * TornadoMath.pow(1f - look, 5f);
                float rx = dx + wx;
                float ry = -dy;
                float rz = dz + wz;
                float glint = TornadoMath.max(0f, (-0.62f * rx + 0.55f * ry - 0.56f * rz) / TornadoMath.sqrt(rx * rx + ry * ry + rz * rz));
                glint = TornadoMath.pow(glint, 60f) * 0.45f;
                float shallow = TornadoMath.max(0f, TornadoMath.min(1f, 1f + height(heights, x, z) * 38f));
                red = 0.0012f + bounce * 0.020f + 0.004f * shallow + mirror * 0.150f * (0.2f + bounce) + glint * 0.5f;
                green = 0.0030f + bounce * 0.028f + 0.016f * shallow + mirror * 0.082f * (0.2f + bounce) + glint * 0.6f;
                blue = 0.0075f + bounce * 0.055f + 0.021f * shallow + mirror * 0.030f * (0.2f + bounce) + glint * 0.8f;
            } else {
                red = skyRed;
                green = skyGreen;
                blue = skyBlue;
                float u = TornadoMath.atan2(dx, dz) * 190f;
                float v = dy * 190f;
                int ix = (int) TornadoMath.floor(u);
                int iy = (int) TornadoMath.floor(v);
                float lucky = hash(ix, iy + 5000);
                if (lucky > 0.972f && dy > 0f) {
                    float ax = u - ix - 0.5f;
                    float ay = v - iy - 0.5f;
                    float twinkle = 0.75f + 0.25f * TornadoMath.sin(view.get(13) * 2f + lucky * 9000f);
                    float star = TornadoMath.exp(-(ax * ax + ay * ay) * 22f) * (lucky - 0.972f) * 26f * twinkle * (1f - haze);
                    red += star;
                    green += star;
                    blue += star * 1.15f;
                }
            }
            if (far < FAR) {
                float fog = 1f - TornadoMath.exp(-TornadoMath.max(0f, far - 2.2f) * 0.20f);
                red += (0.019f - red) * fog;
                green += (0.027f - green) * fog;
                blue += (0.058f - blue) * fog;
            }
            scene.set(3 * id, red);
            scene.set(3 * id + 1, green);
            scene.set(3 * id + 2, blue);
            depth.set(id, far);
        }
    }

    /** One light for everybody: a dim ember for the hungry, warm for most, white for full shelves, and a tower for the hoards, in the color of the monster. */
    static void shine(KernelContext gpu, FloatArray homes, FloatArray jars, FloatArray view, FloatArray depth, IntArray light, int world, int worlds, int monsters, int width, int height) {
        int id = gpu.globalIdx;
        if (id < monsters && world < worlds) {
            float w = jars.get(id);
            float power = power(w);
            if (power > 0f) {
                float x = homes.get(3 * id) - view.get(0);
                float y = homes.get(3 * id + 1) - view.get(1);
                float z = homes.get(3 * id + 2) - view.get(2);
                float ahead = x * view.get(9) + y * view.get(10) + z * view.get(11);
                int from = world == 0 ? 0 : (int) view.get(14);
                int to = world == 0 ? (int) view.get(14) : width;
                if (ahead > 0.05f) {
                    float scale = view.get(12) / ahead;
                    float fx = (x * view.get(3) + y * view.get(4) + z * view.get(5)) * scale + view.get(15 + world);
                    float fy = view.get(18) - (x * view.get(6) + y * view.get(7) + z * view.get(8)) * scale;
                    int px = (int) TornadoMath.floor(fx);
                    int py = (int) TornadoMath.floor(fy);
                    float away = TornadoMath.sqrt(x * x + y * y + z * z);
                    float red = 1f;
                    float green;
                    float blue;
                    if (w < 1f) {
                        float s = TornadoMath.sqrt(w);
                        green = 0.22f + 0.36f * s;
                        blue = 0.03f + 0.17f * s;
                    } else {
                        float s = TornadoMath.min(1f, TornadoMath.log(w) * 0.16f);
                        green = 0.58f + 0.36f * s;
                        blue = 0.20f + 1.05f * s;
                        red = 1f - 0.18f * s;
                    }
                    float bright = view.get(17) * power * TornadoMath.min(4f, 3.2f / (away * away));
                    float twinkle = 0.8f + 0.4f * Monsters.chance(id, (int) (view.get(13) * 5f) + id);
                    bright = bright * twinkle;
                    if (px >= from && px < to && py >= 0 && py < height && away < depth.get(py * width + px) + 0.006f) {
                        int at = 3 * (py * width + px);
                        gpu.atomicAdd(light, at, (int) (bright * red * FINE));
                        gpu.atomicAdd(light, at + 1, (int) (bright * green * FINE));
                        gpu.atomicAdd(light, at + 2, (int) (bright * blue * FINE));
                    }
                    if (w > TOWER && px >= from && px < to) {
                        float huge = TornadoMath.max(0f, TornadoMath.log(w / 2000f)); // a hoard for the history books
                        float tall = TornadoMath.min(0.34f + 0.07f * huge, 0.016f * TornadoMath.exp(1.15f * TornadoMath.log(w / TOWER))) * scale;
                        int wide = (int) TornadoMath.min(8f, 1.2f * huge);
                        int steps = (int) TornadoMath.min(tall, 900f);
                        float beam = 0.022f + 0.075f * TornadoMath.log(w / TOWER);
                        float hue = 6.2832f * Monsters.chance(id, 5); // around the color wheel
                        float r = 0.70f + 0.75f * TornadoMath.cos(hue);
                        float g = 0.60f + 0.62f * TornadoMath.cos(hue - 2.1f);
                        float v = 0.80f + 0.75f * TornadoMath.cos(hue + 2.1f);
                        for (int i = 0; i < steps; i++) {
                            int qy = py - i;
                            float left = 1f - (float) i / steps;
                            float b = beam * (0.25f + 0.75f * left);
                            for (int side = -wide; side <= wide; side++) {
                                int qx = px + side;
                                if (qx >= from && qx < to && qy >= 0 && qy < height && away < depth.get(qy * width + qx) + 0.02f) {
                                    int at = 3 * (qy * width + qx);
                                    gpu.atomicAdd(light, at, (int) (b * TornadoMath.max(0f, r) * FINE));
                                    gpu.atomicAdd(light, at + 1, (int) (b * TornadoMath.max(0f, g) * FINE));
                                    gpu.atomicAdd(light, at + 2, (int) (b * TornadoMath.max(0f, v) * FINE));
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** The lights at a quarter of the size, one value for each thread. */
    static void shrink(KernelContext gpu, IntArray light, FloatArray small, int width, int smallWidth, int smallHeight) {
        int id = gpu.globalIdx;
        if (id < 3 * smallWidth * smallHeight) {
            int pixel = id / 3;
            int color = id - pixel * 3;
            int y = pixel / smallWidth;
            int x = pixel - y * smallWidth;
            float sum = 0f;
            for (int dy = 0; dy < SMALL; dy++) {
                for (int dx = 0; dx < SMALL; dx++) {
                    sum += TornadoMath.min(60f, light.get(3 * ((y * SMALL + dy) * width + x * SMALL + dx) + color) / FINE);
                }
            }
            small.set(id, sum / (SMALL * SMALL));
        }
    }

    /** Blurs in one direction. */
    static void glow(KernelContext gpu, FloatArray from, FloatArray to, int down, int smallWidth, int smallHeight) {
        int id = gpu.globalIdx;
        if (id < 3 * smallWidth * smallHeight) {
            int pixel = id / 3;
            int color = id - pixel * 3;
            int y = pixel / smallWidth;
            int x = pixel - y * smallWidth;
            float sum = 0f;
            float all = 0f;
            for (int i = -GLOW; i <= GLOW; i++) {
                int px = down == 0 ? x + i : x;
                int py = down == 0 ? y : y + i;
                float weight = 1f / (1f + 0.45f * i * i) + 0.02f;
                all += weight;
                if (px >= 0 && px < smallWidth && py >= 0 && py < smallHeight) {
                    sum += weight * from.get(3 * (py * smallWidth + px) + color);
                }
            }
            to.set(id, sum / all);
        }
    }

    static float soft(FloatArray small, float x, float y, int color, int smallWidth, int smallHeight) {
        float sx = TornadoMath.max(0f, TornadoMath.min(x / SMALL - 0.5f, smallWidth - 1.01f));
        float sy = TornadoMath.max(0f, TornadoMath.min(y / SMALL - 0.5f, smallHeight - 1.01f));
        int left = (int) sx;
        int top = (int) sy;
        float fx = sx - left;
        float fy = sy - top;
        int at = 3 * (top * smallWidth + left) + color;
        int below = at + 3 * smallWidth;
        return small.get(at) * (1f - fx) * (1f - fy) + small.get(at + 3) * fx * (1f - fy) + small.get(below) * (1f - fx) * fy + small.get(below + 3) * fx * fy;
    }

    static void develop(KernelContext gpu, FloatArray scene, IntArray light, FloatArray small, FloatArray view, IntArray picture, int width, int height) {
        int id = gpu.globalIdx;
        if (id < width * height) {
            int y = id / width;
            int x = id - y * width;
            int smallWidth = width / SMALL;
            int smallHeight = height / SMALL;
            float red = light.get(3 * id) / FINE + 0.85f * soft(small, x + 0.5f, y + 0.5f, 0, smallWidth, smallHeight);
            float green = light.get(3 * id + 1) / FINE + 0.85f * soft(small, x + 0.5f, y + 0.5f, 1, smallWidth, smallHeight);
            float blue = light.get(3 * id + 2) / FINE + 0.85f * soft(small, x + 0.5f, y + 0.5f, 2, smallWidth, smallHeight);
            red += 1.25f * scene.get(3 * id);
            green += 1.25f * scene.get(3 * id + 1);
            blue += 1.25f * scene.get(3 * id + 2);
            // all colors get darker together, and only very bright light turns white
            float most = TornadoMath.max(red, TornadoMath.max(green, blue));
            float less = 1f / (1f + 0.8f * most);
            float white = most * less;
            white = white * white * white * 0.30f;
            red = red * less + white;
            green = green * less + white;
            blue = blue * less + white;
            float gap = TornadoMath.abs(x + 0.5f - view.get(14));
            if (gap < 1.5f && view.get(14) < width - 1f) {
                float line = TornadoMath.max(0f, TornadoMath.min(1f, (0.56f * height - y) / (0.08f * height))); // it ends above the text
                red = red * (1f - 0.7f * line) + 0.25f * line;
                green = green * (1f - 0.7f * line) + 0.27f * line;
                blue = blue * (1f - 0.7f * line) + 0.30f * line;
            }
            float grain = (hash(x, y + 77) - 0.5f) * 0.007f; // or dark parts would show steps
            int r8 = (int) (255f * TornadoMath.max(0f, TornadoMath.min(1f, TornadoMath.sqrt(red) + grain)));
            int g8 = (int) (255f * TornadoMath.max(0f, TornadoMath.min(1f, TornadoMath.sqrt(green) + grain)));
            int b8 = (int) (255f * TornadoMath.max(0f, TornadoMath.min(1f, TornadoMath.sqrt(blue) + grain)));
            picture.set(id, 0xff000000 | b8 << 16 | g8 << 8 | r8);
        }
    }
}
