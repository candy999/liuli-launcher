package com.snellglass.tv;

/**
 * 「星空銀河」背景的貼圖：從地面看出去的銀河，由右上斜到左下。整張是算出來的，沒有用任何照片。
 *
 * 照實際的樣子一層一層疊：
 * 1. 夜空：很深的藍，靠下緣有一點暖色的大氣輝光。
 * 2. 銀河本身是數不清、分不開的星光：沿著一條帶子，中線最亮往兩邊淡掉；核心（銀心）那一段比較寬、比較亮、偏暖黃，
 *    往兩頭的旋臂變窄、變淡、偏藍白。亮度不是均勻的，是一團一團的恆星雲。
 * 3. 塵埃：擋在星光前面的暗雲。主要的一條「大裂縫」沿著中線、略偏一邊，往右上分岔成兩股；核心附近另外有幾條
 *    一朵一朵往外散的暗雲（不畫細絲：細線看起來像刮痕）。塵埃擋藍光比擋紅光多，所以暗帶的邊緣是褐色的——這裡照消光的算法做，不是另外塗顏色。
 * 4. 發射星雲：暗帶邊上幾個粉紅色的小亮斑（氫的紅光），一兩個偏藍。
 * 5. 星：幾萬顆烤在貼圖裡，銀河裡密、外面疏，被塵埃擋住的地方幾乎沒有。亮的星由背景另外畫。
 *
 * 這個類別只用純 Java（不碰 Android），可以在電腦上單獨跑出圖來調。
 */
final class GalaxyTex {
    static final int W = 1152, H = 648;
    /** 貼圖比畫面四邊各多出這個比例，視差移動時邊緣不露空。 */
    static final float MARGIN = 0.06f;
    private static final float ASPECT = 16f / 9f;
    // 帶子的方向：往右上 31°（畫面座標 y 朝下）。CX/CY 是帶子通過的點，S0 是銀心在帶子上的位置（負的＝偏左下）
    private static final float TH = (float) Math.toRadians(31.0), AX = (float) Math.cos(TH), AY = -(float) Math.sin(TH), NX = -AY, NY = AX;
    private static final float CX = ASPECT * 0.5f, CY = 0.5f, S0 = -0.2f;

    private GalaxyTex() {
    }

    private static float fbm(float x, float y, int oct, int seed) {
        return BgNoise.fbm(x, y, oct, seed);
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

    /** 中線的彎曲（單位：畫面高）。 */
    private static float mid(float s) {
        return 0.034f * (float) Math.sin(s * 2.3f + 0.7f) + 0.016f * (float) Math.sin(s * 5.3f + 2.1f);
    }

    /** 帶子的半寬：銀心那一段鼓起來。 */
    private static float width(float s) {
        return 0.1f + 0.1f * gauss((s - S0) / 0.42f);
    }

    /** 大裂縫的中線：沿著帶子、略偏下側，慢慢擺動。 */
    private static float rift(float s) {
        return mid(s) + 0.014f + 0.1f * (fbm(s * 2.1f + 3f, 0.5f, 3, 61) - 0.5f);
    }

    /** 這一點離觀察者多近（0 遠～1 近）：塵埃最近、恆星雲其次、帶子外面的夜空最遠。視差照這個分層。[u]/[v]＝畫面座標 0～1。 */
    static float depth(float u, float v) {
        float dx = u * ASPECT - CX, dy = v - CY, s = dx * AX + dy * AY, c = dx * NX + dy * NY;
        float w = width(s), band = gauss((c - mid(s)) / (1.5f * w)), lane = gauss((c - rift(s)) / (0.5f * w));
        return sat(0.12f + 0.5f * band + 0.38f * lane);
    }

    /** 帶子座標 → 畫面座標（0～1）。[s]＝沿帶子的位置（畫面高為單位）；[q]＝離中線幾個半寬。 */
    static void place(float s, float q, float[] out) {
        float c = mid(s) + q * width(s);
        out[0] = (CX + s * AX + c * NX) / ASPECT;
        out[1] = CY + s * AY + c * NY;
    }

    /** 這個位置在大裂縫裡多深（0～1）。 */
    static float lane(float s, float q) {
        float w = width(s), c = mid(s) + q * w;
        return gauss((c - rift(s)) / (0.36f * w));
    }

    private interface Rows {
        void run(int j0, int j1);
    }

    private static void rows(Rows body) {
        final int n = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        Thread[] th = new Thread[n];
        for (int t = 0; t < n; t++) {
            final int j0 = H * t / n, j1 = H * (t + 1) / n;
            th[t] = new Thread(() -> body.run(j0, j1), "galaxy-rows");
            th[t].setPriority(Thread.MIN_PRIORITY);
            th[t].start();
        }
        for (Thread t : th) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** 取得貼圖：算過一次就存在快取資料夾，之後直接讀檔。畫法有改就換檔名。要在背景執行緒跑。 */
    static byte[] load(java.io.File dir) {
        java.io.File f = dir == null ? null : new java.io.File(dir, "galaxy-6-" + W + "x" + H + ".rgb");
        if (f != null && f.length() == W * H * 3) {
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                byte[] d = new byte[W * H * 3];
                in.readFully(d);
                return d;
            } catch (java.io.IOException e) {
                // 讀不到就重算
            }
        }
        byte[] d = build();
        if (f != null) {
            java.io.File tmp = new java.io.File(dir, f.getName() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(d);
            } catch (java.io.IOException e) {
                tmp.delete();
                return d;
            }
            if (!tmp.renameTo(f)) tmp.delete();
        }
        return d;
    }

    // 發射星雲：{沿帶子的位置, 離中線（半寬的倍數）, 半徑, 亮度, 0＝粉紅 1＝藍}
    private static final float[][] KNOTS = {
            {-0.33f, 0.5f, 0.015f, 0.3f, 0}, {-0.14f, 0.66f, 0.02f, 0.34f, 0}, {-0.06f, 0.46f, 0.009f, 0.34f, 0},
            {0.08f, -0.45f, 0.013f, 0.26f, 0}, {0.3f, 0.5f, 0.012f, 0.26f, 0}, {0.55f, -0.3f, 0.012f, 0.22f, 0},
            {-0.5f, -0.3f, 0.012f, 0.22f, 0}, {-0.2f, -1.1f, 0.028f, 0.12f, 1}, {0.44f, 0.95f, 0.024f, 0.1f, 1},
            // 2＝暗帶中間透出來的年輕星團：一片淡淡的藍紫色
            {0.2f, 0.22f, 0.05f, 0.3f, 2}, {-0.04f, 0.1f, 0.04f, 0.26f, 2}, {-0.4f, 0.3f, 0.045f, 0.24f, 2}, {0.5f, 0.05f, 0.04f, 0.2f, 2}, {-0.22f, 0.4f, 0.03f, 0.2f, 2}};

    /**
     * 光暈：亮的地方的光往外暈開，蓋到旁邊的暗帶上——長時間曝光的照片裡，白色的恆星雲邊緣就是這樣糊進黑色裡的。
     * 把亮部取出來縮成 1/4，模糊兩種大小再加回去：小的保持原色，大的帶一點黃。
     */
    private static void bloom(float[] px) {
        final int bw = W / 4, bh = H / 4;
        float[] src = new float[bw * bh * 3];
        for (int j = 0; j < bh; j++) {
            for (int i = 0; i < bw; i++) {
                for (int ch = 0; ch < 3; ch++) {
                    float sum = 0f;
                    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) sum += px[((j * 4 + y) * W + i * 4 + x) * 3 + ch];
                    src[(j * bw + i) * 3 + ch] = Math.max(0f, sum / 16f - 0.1f);
                }
            }
        }
        float[] near = blur(src, bw, bh, 3), wide = blur(src, bw, bh, 9);
        for (int j = 0; j < H; j++) {
            float fy = Math.max(0f, Math.min(bh - 1.001f, (j + 0.5f) / 4f - 0.5f));
            int y0 = (int) fy;
            float ty = fy - y0;
            for (int i = 0; i < W; i++) {
                float fx = Math.max(0f, Math.min(bw - 1.001f, (i + 0.5f) / 4f - 0.5f));
                int x0 = (int) fx, a = (y0 * bw + x0) * 3, b = a + bw * 3;
                float tx = fx - x0;
                for (int ch = 0; ch < 3; ch++) {
                    float n = (near[a + ch] * (1f - tx) + near[a + 3 + ch] * tx) * (1f - ty) + (near[b + ch] * (1f - tx) + near[b + 3 + ch] * tx) * ty;
                    float w = (wide[a + ch] * (1f - tx) + wide[a + 3 + ch] * tx) * (1f - ty) + (wide[b + ch] * (1f - tx) + wide[b + 3 + ch] * tx) * ty;
                    px[(j * W + i) * 3 + ch] += 0.36f * n + 0.3f * w * (ch == 0 ? 1f : ch == 1 ? 0.9f : 0.62f);
                }
            }
        }
    }

    /** 三次方框模糊（近似高斯），半徑 [r] 格。 */
    private static float[] blur(float[] in, int w, int h, int r) {
        float[] a = in.clone(), b = new float[in.length];
        for (int pass = 0; pass < 3; pass++) {
            for (int j = 0; j < h; j++) {
                for (int ch = 0; ch < 3; ch++) {
                    float sum = 0f;
                    for (int i = -r; i <= r; i++) sum += a[(j * w + Math.max(0, Math.min(w - 1, i))) * 3 + ch];
                    for (int i = 0; i < w; i++) {
                        b[(j * w + i) * 3 + ch] = sum / (2 * r + 1);
                        sum += a[(j * w + Math.min(w - 1, i + r + 1)) * 3 + ch] - a[(j * w + Math.max(0, i - r)) * 3 + ch];
                    }
                }
            }
            for (int i = 0; i < w; i++) {
                for (int ch = 0; ch < 3; ch++) {
                    float sum = 0f;
                    for (int j = -r; j <= r; j++) sum += b[(Math.max(0, Math.min(h - 1, j)) * w + i) * 3 + ch];
                    for (int j = 0; j < h; j++) {
                        a[(j * w + i) * 3 + ch] = sum / (2 * r + 1);
                        sum += b[(Math.min(h - 1, j + r + 1) * w + i) * 3 + ch] - b[(Math.max(0, j - r) * w + i) * 3 + ch];
                    }
                }
            }
        }
        return a;
    }

    /** 生成整張貼圖（RGB，第一列是畫面上緣）。要在背景執行緒跑。 */
    static byte[] build() {
        final float[] px = new float[W * H * 3], tau = new float[W * H], dens = new float[W * H], farK = new float[W * H];
        rows((j0, j1) -> {
            for (int j = j0; j < j1; j++) {
                for (int i = 0; i < W; i++) {
                    float u = (i + 0.5f) / W * (1f + 2f * MARGIN) - MARGIN, v = (j + 0.5f) / H * (1f + 2f * MARGIN) - MARGIN;
                    float x = u * ASPECT, y = v, dx = x - CX, dy = y - CY;
                    float s = dx * AX + dy * AY, c = dx * NX + dy * NY;
                    float w = width(s), cm = c - mid(s), q = cm / w;
                    float core = gauss((s - S0) / 0.46f), bulge = core * gauss(q / 1.15f);

                    // ---- 星光：窄的亮帶＋寬的暈；沿著帶子，銀心最亮
                    float along = 0.44f + 0.9f * core + 0.14f * gauss((s - 0.55f) / 0.25f);
                    float prof = 0.78f * gauss(q) + 0.22f * gauss(q / 2.7f);
                    // 一團一團的恆星雲：雜訊沿帶子方向拉長，先用另一層雜訊把座標推歪，才不會一條一條很規則
                    float wx = s + 0.09f * (fbm(s * 2.4f, c * 2.4f, 3, 11) - 0.5f), wy = c + 0.07f * (fbm(s * 2.4f + 4.1f, c * 2.4f + 1.7f, 3, 12) - 0.5f);
                    float cloud = fbm(wx * 3.2f, wy * 8.5f, 5, 21), fine = fbm(wx * 13f, wy * 22f, 4, 23);
                    float lum = along * prof * (0.3f + 1.9f * cloud * cloud) * (0.7f + 0.6f * fine);
                    // 幾團特別亮的恆星雲（銀心兩側、盾牌座那一帶）
                    lum += 0.62f * gauss((s - (S0 + 0.02f)) / 0.12f) * gauss((cm + 0.4f * w) / (0.42f * w)) * (0.6f + 0.8f * fine);
                    lum += 0.26f * gauss((s - 0.24f) / 0.07f) * gauss((cm + 0.25f * w) / (0.4f * w)) * (0.6f + 0.8f * fine);
                    lum += 0.2f * gauss((s + 0.56f) / 0.09f) * gauss((cm - 0.2f * w) / (0.45f * w)) * (0.6f + 0.8f * fine);

                    // ---- 塵埃（消光量 t）。真的塵埃是雲，不是線：一團一團、邊緣捲曲、往外一朵一朵散開。
                    // 所以全部用雲狀的雜訊畫，座標先推歪兩層（大的推出團塊，小的推出捲邊），濃淡用寬的過渡，不畫細絲
                    float d1x = s + 0.2f * (fbm(s * 2.4f + 1f, c * 2.4f, 3, 41) - 0.5f), d1y = c + 0.16f * (fbm(s * 2.4f + 6f, c * 2.4f + 3f, 3, 42) - 0.5f);
                    float d2x = d1x + 0.075f * (fbm(d1x * 7f, d1y * 7f, 3, 43) - 0.5f), d2y = d1y + 0.075f * (fbm(d1x * 7f + 4f, d1y * 7f + 8f, 3, 44) - 0.5f);
                    float wd = width(d2x), rc = d2y - rift(d2x);
                    float billow = fbm(d2x * 4.2f, d2y * 8.5f, 5, 45), grain = fbm(d2x * 12f, d2y * 17f, 4, 46);
                    // 大裂縫：一串相連的雲團，有濃有淡、有缺口
                    float t = 3f * gauss(rc / (0.37f * wd)) * smooth(0.22f, 0.72f, billow * 1.25f) * (0.72f + 0.56f * grain)
                            * (0.36f + 0.64f * core + 0.22f * gauss((s - 0.45f) / 0.3f));
                    // 往右上分出去的第二股
                    float split = smooth(S0 + 0.05f, S0 + 0.75f, s), rc2 = rc + (0.55f * wd + 0.03f) * split;
                    t += 1.7f * split * gauss(rc2 / (0.25f * wd)) * smooth(0.26f, 0.74f, fbm(d2x * 5.5f + 3f, d2y * 10f, 4, 47) * 1.2f);
                    // 從裂縫往兩邊散出去的雲朵：離裂縫越遠越少，銀心附近最多
                    float plume = smooth(0.45f, 0.74f, fbm(d2x * 3.1f + 9f, d2y * 5.2f, 5, 53));
                    t += 2f * plume * gauss(rc / (1.2f * wd)) * (0.55f + 0.45f * grain) * gauss((s - S0 - 0.05f) / 0.55f);
                    // 更外面零星的幾朵
                    t += 0.9f * smooth(0.58f, 0.82f, fbm(d2x * 5.2f + 19f, d2y * 8.5f, 4, 57)) * gauss(q / 1.3f);
                    // 最外圈很淡的薄塵
                    t += 0.8f * gauss(rc / (0.9f * wd)) * Math.max(0f, billow - 0.44f) * (0.5f + core);
                    // 斑駁：塵埃不是均勻的一片，近看是一塊濃一塊淡
                    t *= (0.85f + 0.3f * fbm(x * 6f, y * 6f, 2, 59)) * (0.55f + 0.9f * fbm(x * 15f, y * 15f, 3, 58));
                    // 塵埃的外緣（有一點塵、還不濃）：後面的星光從這裡透出來
                    float rim = smooth(0.25f, 0.8f, t) * (1f - smooth(0.9f, 2f, t)) * smooth(0.38f, 0.7f, fbm(s * 7f + 5f, c * 7f, 3, 84));

                    // 裂縫兩側各一排特別亮的恆星雲：照片裡最白的就是貼著暗帶的這兩道
                    float side = Math.abs(rc) / w;
                    float flank = gauss((side - 0.62f) / 0.3f) * (0.25f + 1.6f * cloud * cloud) * (0.6f + 0.8f * fine);
                    lum += 0.5f * flank * along;

                    // ---- 星光的顏色：銀心暖黃，帶子本身奶白，旋臂和外圍偏藍白
                    float warm = sat(bulge * 1.15f), cool = sat(1f - core * 0.9f) * 0.8f;
                    // 貼著暗帶的亮雲是白裡帶一點淡紫
                    float wh = sat(flank * 0.9f) * (1f - 0.6f * warm);
                    float cr = 1f - 0.3f * cool, cg = 0.92f - 0.1f * warm - 0.12f * cool + 0.03f * wh, cb = 0.84f - 0.36f * warm + 0.18f * cool + 0.16f * wh;

                    // ---- 夜空
                    float sky = 0.7f + 0.6f * fbm(x * 1.2f, y * 1.2f, 3, 71);
                    float glow = (float) Math.exp(-(1f - v) / 0.16f);          // 靠下緣的大氣輝光
                    // 離銀河遠的地方壓暗：那裡是放時鐘、天氣和文字的位置
                    float far = 0.42f + 0.58f * gauss(q / 3.4f);
                    sky *= far;
                    glow *= 0.45f;
                    float r = 0.010f * sky + 0.06f * glow, g = 0.021f * sky + 0.038f * glow, b = 0.052f * sky + 0.02f * glow;
                    // 帶子周圍很淡的藍色散射
                    float haze = gauss(q / 3.6f) * (0.5f + 0.5f * core);
                    r += 0.012f * haze;
                    g += 0.026f * haze;
                    b += 0.058f * haze;

                    // 星光被塵埃擋掉：藍的擋得多、紅的擋得少
                    float l2 = lum * 0.7f;
                    r += l2 * cr * (float) Math.exp(-t * 0.82f);
                    g += l2 * cg * (float) Math.exp(-t * 1.14f);
                    b += l2 * cb * (float) Math.exp(-t * 1.5f);
                    // 最濃的地方帶一點很暗的紫
                    float deep = smooth(1.4f, 3f, t);
                    r += 0.012f * deep;
                    g += 0.002f * deep;
                    b += 0.02f * deep;
                    // 塵埃後面透出來的光：靠銀心是暖白，往兩頭轉成紅紫。很淡，只是把暗帶的邊襯出來
                    float hot = sat(core * 1.2f), back = rim * along * prof * 0.085f;
                    r += back;
                    g += back * (0.84f * hot + 0.34f * (1f - hot));
                    b += back * (0.66f * hot + 0.6f * (1f - hot));

                    // ---- 發射星雲
                    for (float[] kn : KNOTS) {
                        float ds = s - kn[0], dc = cm - kn[1] * width(kn[0]);
                        float rr = (ds * ds + dc * dc) / (kn[2] * kn[2]);
                        if (rr > 9f) continue;
                        float e = (float) Math.exp(-rr) * kn[3] * (0.45f + 1.1f * fbm(s * 38f, c * 38f, 3, 81)) * (float) Math.exp(-t * (kn[4] == 2f ? 0.22f : 0.5f));
                        if (kn[4] == 2f) {
                            r += e * 0.62f;
                            g += e * 0.6f;
                            b += e;
                        } else if (kn[4] == 0f) {
                            r += e;
                            g += e * 0.26f;
                            b += e * 0.4f;
                        } else {
                            r += e * 0.35f;
                            g += e * 0.55f;
                            b += e;
                        }
                    }
                    int p = (j * W + i) * 3;
                    px[p] = r;
                    px[p + 1] = g;
                    px[p + 2] = b;
                    tau[j * W + i] = t;
                    dens[j * W + i] = along * prof;
                    farK[j * W + i] = gauss(q / 3.4f);
                }
            }
        });
        // ---- 星：一半照銀河的密度抽（丟骰子，密度不夠就不放），一半滿天均勻撒；被塵埃擋住的變暗
        final int tries = 420000;
        for (int n = 0; n < tries; n++) {
            int i = 1 + (int) (BgNoise.hash(n, 7, 301) * (W - 2)), j = 1 + (int) (BgNoise.hash(n, 11, 302) * (H - 2));
            int q = j * W + i;
            boolean inBand = n % 6 != 0;
            if (inBand && BgNoise.hash(n, 19, 305) > dens[q] * 1.1f) continue;
            if (!inBand && BgNoise.hash(n, 19, 305) > 0.35f + 0.65f * farK[q]) continue;
            float m = BgNoise.hash(n, 13, 303), m3 = m * m * m, m9 = m3 * m3 * m3, a = (0.026f + 0.09f * m3 + 0.85f * m9 * m9 * m) * (float) Math.exp(-tau[q] * (inBand ? 1.1f : 0.5f)) * (0.55f + 0.45f * farK[q]);
            float tc = BgNoise.hash(n, 17, 304);
            if (tau[q] > 1.5f && BgNoise.hash(n, 23, 306) < 0.05f) {      // 墨裡面零星的幾顆：紫的、藍的，不被擋
                boolean violet = tc < 0.55f;
                float av = 0.1f + 0.45f * m3;
                px[q * 3] += (violet ? 0.72f : 0.4f) * av;
                px[q * 3 + 1] += (violet ? 0.45f : 0.62f) * av;
                px[q * 3 + 2] += av;
                continue;
            }
            if (a < 0.02f) continue;
            // 色溫：橘、黃白、白、藍白
            float cr = tc < 0.14f ? 1f : tc < 0.42f ? 1f : tc < 0.74f ? 0.95f : 0.72f, cg = tc < 0.14f ? 0.66f : tc < 0.42f ? 0.88f : tc < 0.74f ? 0.96f : 0.84f,
                    cb = tc < 0.14f ? 0.4f : tc < 0.42f ? 0.7f : tc < 0.74f ? 1f : 1f;
            int p = q * 3;
            px[p] += cr * a;
            px[p + 1] += cg * a;
            px[p + 2] += cb * a;
            if (a > 0.5f) {                                    // 亮一點的：往旁邊暈開一格
                float h = a * 0.22f;
                for (int o : new int[]{-3, 3, -W * 3, W * 3}) {
                    px[p + o] += cr * h;
                    px[p + o + 1] += cg * h;
                    px[p + o + 2] += cb * h;
                }
            }
        }
        // ---- 銀河中間的藍星和紫星：年輕的亮星，顏色很飽和，一小群一小群聚在暗帶附近
        for (int cl = 0; cl < 22; cl++) {
            float cs = BgNoise.hash(cl, 3, 321) * 1.8f - 0.9f, cc = rift(cs) + (BgNoise.hash(cl, 5, 322) - 0.5f) * 1.3f * width(cs);
            float rad = 0.014f + 0.04f * BgNoise.hash(cl, 7, 323);
            boolean violet = BgNoise.hash(cl, 9, 324) < 0.45f;
            int count = 26 + (int) (60 * BgNoise.hash(cl, 11, 325));
            for (int n = 0; n < count; n++) {
                double ang = BgNoise.hash(cl * 131 + n, 13, 326) * Math.PI * 2, rr = rad * Math.sqrt(-Math.log(1e-3 + BgNoise.hash(cl * 131 + n, 15, 327))) * 0.75;
                float ps = cs + (float) (Math.cos(ang) * rr), pc = cc + (float) (Math.sin(ang) * rr);
                float u = (CX + ps * AX + pc * NX) / ASPECT, v = CY + ps * AY + pc * NY;
                int i = (int) ((u + MARGIN) / (1f + 2f * MARGIN) * W), j = (int) ((v + MARGIN) / (1f + 2f * MARGIN) * H);
                if (i < 2 || j < 2 || i >= W - 2 || j >= H - 2) continue;
                float m = BgNoise.hash(cl * 131 + n, 17, 328), a = 0.14f + 0.95f * m * m * m;
                boolean vi = violet ^ (BgNoise.hash(cl * 131 + n, 19, 329) < 0.25f);
                float cr = vi ? 0.7f : 0.34f, cg = vi ? 0.36f : 0.56f, cb = 1f;
                int p = (j * W + i) * 3;
                px[p] += cr * a;
                px[p + 1] += cg * a;
                px[p + 2] += cb * a;
                if (a > 0.4f) {
                    float h = a * 0.3f;
                    for (int o : new int[]{-3, 3, -W * 3, W * 3}) {
                        px[p + o] += cr * h;
                        px[p + o + 1] += cg * h;
                        px[p + o + 2] += cb * h;
                    }
                }
            }
        }
        bloom(px);
        byte[] out = new byte[W * H * 3];
        for (int p = 0; p < W * H; p++) {
            // 壓進 0～1（亮的地方慢慢飽和，不會一片死白），飽和度只拉一點點——真的銀河顏色很淡
            float r = 1f - (float) Math.exp(-1.7f * px[p * 3]), g = 1f - (float) Math.exp(-1.7f * px[p * 3 + 1]), b = 1f - (float) Math.exp(-1.7f * px[p * 3 + 2]);
            float l = 0.3f * r + 0.5f * g + 0.2f * b;
            out[p * 3] = (byte) (sat(l + (r - l) * 1.22f) * 255f + 0.5f);
            out[p * 3 + 1] = (byte) (sat(l + (g - l) * 1.22f) * 255f + 0.5f);
            out[p * 3 + 2] = (byte) (sat(l + (b - l) * 1.22f) * 255f + 0.5f);
        }
        return out;
    }
}
