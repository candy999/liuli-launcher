package com.snellglass.tv;

/** 背景用的雜訊（純 Java，不碰 Android）：雜湊、數值雜訊、碎形雜訊。 */
final class BgNoise {
    private BgNoise() {
    }

    /** 0～1 的雜湊。 */
    static float hash(int x, int y, int seed) {
        int v = x * 374761393 + y * 668265263 + seed * 1442695041;
        v = (v ^ (v >>> 13)) * 1274126177;
        return ((v ^ (v >>> 16)) & 0xFFFFFF) / 16777216f;
    }

    /** 平滑內插的數值雜訊，0～1。 */
    static float noise(float x, float y, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float fx = x - xi, fy = y - yi, ux = fx * fx * (3f - 2f * fx), uy = fy * fy * (3f - 2f * fy);
        float a = hash(xi, yi, seed), b = hash(xi + 1, yi, seed), c = hash(xi, yi + 1, seed), d = hash(xi + 1, yi + 1, seed);
        float top = a + (b - a) * ux;
        return top + (c + (d - c) * ux - top) * uy;
    }

    /** 碎形雜訊（幾層數值雜訊疊起來），0～1。 */
    static float fbm(float x, float y, int octaves, int seed) {
        float sum = 0f, amp = 0.5f, f = 1f, norm = 0f;
        for (int o = 0; o < octaves; o++) {
            sum += amp * noise(x * f, y * f, seed + o * 17);
            norm += amp;
            amp *= 0.55f;
            f *= 2.03f;
        }
        return sum / norm;
    }
}
