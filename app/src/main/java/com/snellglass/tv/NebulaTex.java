package com.snellglass.tv;

/**
 * 「星雲」背景的貼圖：用碎形雜訊畫一片恆星誕生區——左上是藍色的絲狀雲、中間是被年輕恆星吹出來的亮藍空腔、
 * 空腔邊緣一圈橘色的塵埃與暗紅色的塵柱、右邊是紅色與紫色的氫雲。構圖參考船底座星雲一帶的紅外線影像，
 * 顏色刻意調得比較豔。整張是算出來的，沒有用任何照片。
 * 這個類別只用純 Java（不碰 Android），可以在電腦上單獨跑出圖來調。
 */
final class NebulaTex {
    static final int W = 768, H = 432;
    /** 貼圖比畫面四邊各多出這個比例，視差移動時邊緣不露空。 */
    static final float MARGIN = 0.06f;
    private static final float ASPECT = 16f / 9f, BX = 0.95f, BY = 0.5f, BR = 0.25f;

    private NebulaTex() {
    }

    private static float fbm(float x, float y, int oct, int seed) {
        return BgNoise.fbm(x, y, oct, seed);
    }

    /** 脊狀雜訊：0～1，1 是脊線。拿來畫絲狀的雲和塵埃帶。 */
    private static float ridge(float x, float y, int oct, int seed) {
        float sum = 0f, amp = 0.5f, f = 1f, norm = 0f;
        for (int o = 0; o < oct; o++) {
            float n = 1f - Math.abs(2f * BgNoise.noise(x * f, y * f, seed + o * 31) - 1f);
            sum += amp * n * n;
            norm += amp;
            amp *= 0.55f;
            f *= 2.07f;
        }
        return sum / norm;
    }

    private static float sat(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static float smooth(float a, float b, float v) {
        float t = sat((v - a) / (b - a));
        return t * t * (3f - 2f * t);
    }

    private static float gauss(float v) {
        return (float) Math.exp(-v * v);
    }

    /** 這一點離觀察者多近（0 遠～1 近）：塵埃邊緣最近、空腔裡面最遠。視差照這個分層。[u]/[v]＝畫面座標 0～1。 */
    static float depth(float u, float v) {
        float x = u * ASPECT, y = v;
        float wx = x + 0.35f * (fbm(x * 1.3f, y * 1.3f, 3, 201) - 0.5f), wy = y + 0.35f * (fbm(x * 1.3f + 5.2f, y * 1.3f + 1.3f, 3, 202) - 0.5f);
        float dx = wx - BX, dy = wy - BY, rr = (float) Math.sqrt(dx * dx + dy * dy);
        float inside = smooth(BR, BR * 0.5f, rr), halo = gauss((rr - BR) / 0.12f);
        return sat(0.3f + 0.55f * fbm(x * 1.1f, y * 1.1f, 2, 231) + 0.35f * halo - 0.45f * inside);
    }

    /** 生成整張貼圖（RGB，第一列是畫面上緣）。要在背景執行緒跑。 */
    static byte[] build() {
        float[] px = new float[W * H * 3];
        for (int j = 0; j < H; j++) {
            for (int i = 0; i < W; i++) {
                float u = -MARGIN + (i + 0.5f) / W * (1f + 2f * MARGIN), v = -MARGIN + (j + 0.5f) / H * (1f + 2f * MARGIN);
                float x = u * ASPECT, y = v;
                // 兩層扭曲：大的決定雲的走向，小的把邊緣拉成絲
                float wx = x + 0.35f * (fbm(x * 1.3f, y * 1.3f, 4, 201) - 0.5f), wy = y + 0.35f * (fbm(x * 1.3f + 5.2f, y * 1.3f + 1.3f, 4, 202) - 0.5f);
                float qx = wx + 0.14f * (fbm(wx * 4f, wy * 4f, 3, 203) - 0.5f), qy = wy + 0.14f * (fbm(wx * 4f + 2.7f, wy * 4f + 8.1f, 3, 204) - 0.5f);
                float d = fbm(qx * 2.2f, qy * 2.2f, 6, 210), wisp = ridge(qx * 3.2f, qy * 3.2f, 5, 211);
                wisp = wisp * wisp * wisp * 2.2f;

                // 空腔：扭曲過的座標量距離，邊緣就不是正圓
                float dx = wx - BX + 0.16f * (fbm(x * 2.3f, y * 2.3f, 3, 205) - 0.5f), dy = wy - BY + 0.16f * (fbm(x * 2.3f + 3.1f, y * 2.3f + 7.7f, 3, 206) - 0.5f);
                float rr = (float) Math.sqrt(dx * dx + dy * dy);
                float inside = smooth(BR, BR * 0.55f, rr), rim = gauss((rr - BR) / 0.024f) * smooth(0.32f, 0.62f, fbm(x * 2.6f + 1.3f, y * 2.6f, 3, 242)), halo = rr > BR ? gauss((rr - BR) / 0.15f) : 1f;

                // 各種顏色的雲分佈在哪裡
                float un = x / ASPECT, lowf = fbm(wx * 1.1f, wy * 1.1f, 3, 230) - 0.5f;
                float mBlue = sat(0.95f - un * 1.2f - y * 0.35f + lowf * 1.1f);
                float mOrange = gauss((y - 0.7f) / 0.26f) * sat(1.0f - un * 1.6f + lowf);
                float mRed = smooth(0.5f, 0.92f, un + lowf * 0.5f);
                float mPurple = mRed * smooth(0.4f, 0.95f, y + lowf * 0.4f);
                mRed *= 1f - 0.6f * mPurple;

                float dc = Math.max(0f, d - 0.36f) * 2.2f;
                float blue = mBlue * (0.03f + 1.5f * dc * dc + 0.95f * wisp * (0.25f + d)) * (1f - 0.6f * inside) * (1f - 0.75f * mOrange);
                float cavN = fbm(qx * 5f, qy * 5f, 4, 240);
                float cavity = inside * (0.12f + 1.1f * cavN * cavN);
                float orange = mOrange * (0.04f + 1.3f * dc * dc + 0.3f * wisp) + rim * (0.25f + 1.0f * ridge(qx * 6f, qy * 6f, 3, 241)) + halo * (1f - inside) * 0.3f * dc;
                float redN = fbm(qx * 2.6f + 9f, qy * 2.6f, 5, 250);
                float red = mRed * (0.03f + 2.6f * redN * redN * redN * redN + 0.3f * wisp * redN);
                float purN = fbm(qx * 2.4f + 4f, qy * 2.4f + 6f, 5, 251);
                float purple = mPurple * (0.03f + 2.0f * purN * purN * purN + 0.25f * wisp * purN);

                // 暗塵：細的脊線，集中在空腔邊緣和橘色那一帶
                float dn = ridge(qx * 5f + 3f, qy * 5f, 5, 260);
                dn = dn * dn * dn;
                float dust = sat(dn * dn * 7f * (0.1f + 0.9f * halo * (1f - inside) + 0.6f * mOrange));
                dust = Math.min(0.94f, dust);
                float keep = 1f - dust;

                float r = (blue * 0.12f + cavity * 0.3f + orange * 1f + red * 1f + purple * 0.34f) * keep + dust * 0.08f;
                float g = (blue * 0.46f + cavity * 0.66f + orange * 0.42f + red * 0.07f + purple * 0.16f) * keep + dust * 0.012f;
                float b = (blue * 1f + cavity * 1f + orange * 0.05f + red * 0.16f + purple * 0.95f) * keep + dust * 0.008f;
                int p = (j * W + i) * 3;
                px[p] = 0.006f + r;
                px[p + 1] = 0.01f + g;
                px[p + 2] = 0.03f + b;
            }
        }
        // 很遠的暗星烤進貼圖（跟著星雲一起動）；亮的星由背景另外畫
        for (int s = 0; s < 3200; s++) {
            int i = 1 + (int) (BgNoise.hash(s, 7, 301) * (W - 2)), j = 1 + (int) (BgNoise.hash(s, 11, 302) * (H - 2));
            float m = BgNoise.hash(s, 13, 303), a = 0.05f + 0.55f * m * m * m * m, t = BgNoise.hash(s, 17, 304);
            float cr = t < 0.3f ? 1f : t < 0.75f ? 0.92f : 0.7f, cg = t < 0.3f ? 0.66f : t < 0.75f ? 0.92f : 0.82f, cb = t < 0.3f ? 0.38f : t < 0.75f ? 0.9f : 1f;
            int p = (j * W + i) * 3;
            px[p] += cr * a;
            px[p + 1] += cg * a;
            px[p + 2] += cb * a;
        }
        byte[] out = new byte[W * H * 3];
        for (int p = 0; p < W * H; p++) {
            // 壓進 0～1（亮的地方慢慢飽和，不會一片死白），再把飽和度拉高
            float r = 1f - (float) Math.exp(-1.5f * px[p * 3]), g = 1f - (float) Math.exp(-1.5f * px[p * 3 + 1]), b = 1f - (float) Math.exp(-1.5f * px[p * 3 + 2]);
            float l = 0.3f * r + 0.5f * g + 0.2f * b;
            out[p * 3] = (byte) (sat(l + (r - l) * 1.45f) * 255f + 0.5f);
            out[p * 3 + 1] = (byte) (sat(l + (g - l) * 1.45f) * 255f + 0.5f);
            out[p * 3 + 2] = (byte) (sat(l + (b - l) * 1.45f) * 255f + 0.5f);
        }
        return out;
    }
}
