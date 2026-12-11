package com.snellglass.tv;

/**
 * 粒子類背景：星空銀河、深海。外觀參照琉璃 Launcher 的同名背景重新寫成。
 * 星點、微粒都是四個頂點的小圓點（原生解析度、次像素定位）；大片的柔光算進底色那一層的頂點顏色。
 */
final class BgParticles {
    private static final float LW = Backdrop.LW, LH = Backdrop.LH;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3];

    BgParticles(Backdrop b) {
        this.b = b;
    }

    /** GL 環境重建：貼圖沒了，要重新生成、上傳。 */
    void reset() {
        auxOwner = -1;
        carinaAsked = false;
        carinaPending = null;
        galaxyAsked = false;
        galaxyPending = null;
    }

    void build(int style) {
        if (style == Backdrop.GALAXY) galaxy();
        else if (style == Backdrop.NEBULA) nebula();
        else deepsea();
    }

    private float[] c(float[] out, float dh, float s, float l) {
        float[] r = b.hslV(dh, s, l);
        out[0] = r[0];
        out[1] = r[1];
        out[2] = r[2];
        return out;
    }

    private static float h(int a, int bb) {
        return BgVector.hash01(a, bb);
    }

    private static float exp(float x) {
        return (float) Math.exp(x);
    }

    private static float sin(double x) {
        return (float) Math.sin(x);
    }

    private static float frac(double v) {
        return (float) (v - Math.floor(v));
    }

    // ---------------------------------------------------------------- 共用的雜訊（別的樣式也在用）

    private static float nhash(int x, int y, int seed) {
        int v = x * 374761393 + y * 668265263 + seed * 1442695041;
        v = (v ^ (v >>> 13)) * 1274126177;
        return ((v ^ (v >>> 16)) & 0xFFFFFF) / 16777216f;
    }

    static float noise(float x, float y, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float fx = x - xi, fy = y - yi, ux = fx * fx * (3f - 2f * fx), uy = fy * fy * (3f - 2f * fy);
        float a = nhash(xi, yi, seed), bb = nhash(xi + 1, yi, seed), cc = nhash(xi, yi + 1, seed), d = nhash(xi + 1, yi + 1, seed);
        float top = a + (bb - a) * ux;
        return top + (cc + (d - cc) * ux - top) * uy;
    }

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

    // ---------------------------------------------------------------- 星空銀河

    // 四層：貼圖（銀河本身，照遠近位移）→ 遠的星 → 會閃的星 → 亮星（柔光、星芒）→ 最前面漂流的星點和它們之間的連線
    private static final int GFAR = 1500, GMID = 620, GNEAR = 30, GNET = 64, GPULSE = 80;
    private float[] gxX, gxY, gxA, gxDepth;
    private byte[] gxC;
    private volatile byte[] galaxyPending;
    private boolean galaxyAsked;
    private final float[] netX = new float[GNET], netY = new float[GNET], netZ = new float[GNET], netF = new float[GNET];
    private final float[] plX = new float[GPULSE], plY = new float[GPULSE], plA = new float[GPULSE];
    // 連線、星點、流星的顏色：星光的藍白，不跟主色
    // 星的顏色：橘、暖白、白、藍白、藍、紫。銀河裡的星藍和紫的比例高（年輕的亮星）
    private static final float[][] GCOL = {{1f, 0.62f, 0.34f}, {1f, 0.86f, 0.66f}, {1f, 1f, 1f}, {0.72f, 0.84f, 1f}, {0.42f, 0.6f, 1f}, {0.74f, 0.5f, 1f}};
    /** 最前面幾顆是特別大的亮星，放在銀河附近。 */
    private static final int GBIG = 7;
    private static final float[] NETCOL = {0.72f, 0.84f, 1f}, PULSECOL = {1f, 0.95f, 0.86f};

    /**
     * 星的位置只算一次。遠的和會閃的星有六成沿著銀河抽（越靠中線越密、塵埃暗帶裡少），其餘滿天均勻；亮星滿天均勻。
     */
    private void seedGalaxy() {
        int n = GFAR + GMID + GNEAR;
        gxX = new float[n];
        gxY = new float[n];
        gxA = new float[n];
        gxC = new byte[n];
        float[] uv = new float[2];
        for (int i = 0; i < n; i++) {
            boolean placed = false;
            if (i < GFAR + GMID && h(i, 211) < 0.6f) {
                for (int k = 0; k < 4 && !placed; k++) {          // 落在暗帶裡就重抽，最多四次
                    float sAlong = h(i * 4 + k, 212) * 2.3f - 1.15f;
                    float g = (h(i * 4 + k, 213) + h(i * 4 + k, 214) + h(i * 4 + k, 215) - 1.5f) * 1.5f;
                    GalaxyTex.place(sAlong, g, uv);
                    placed = uv[0] > -0.08f && uv[0] < 1.08f && uv[1] > -0.08f && uv[1] < 1.08f && h(i * 4 + k, 216) > 0.85f * GalaxyTex.lane(sAlong, g);
                }
            }
            if (!placed) {
                uv[0] = h(i, 201) * 1.16f - 0.08f;
                uv[1] = h(i, 202) * 1.16f - 0.08f;
            }
            gxX[i] = uv[0];
            gxY[i] = uv[1];
            float m = h(i, 203);
            gxA[i] = i < GFAR ? 0.14f + 0.5f * m * m : i < GFAR + GMID ? 0.36f + 0.58f * m : 0.55f + 0.45f * m;
            if (!placed && i < GFAR + GMID) gxA[i] *= 0.6f;       // 銀河外面的星暗一點：那裡是文字的位置
            float t = h(i, 204);
            if (i >= GFAR + GMID && i < GFAR + GMID + GBIG) {      // 大星：沿著銀河放，白、藍、紫
                GalaxyTex.place(h(i, 217) * 1.7f - 0.85f, (h(i, 218) - 0.5f) * 2.2f, uv);
                gxX[i] = uv[0];
                gxY[i] = uv[1];
                gxA[i] = 1f;
                gxC[i] = (byte) (t < 0.4f ? 2 : t < 0.7f ? 4 : t < 0.88f ? 5 : 1);
            } else if (placed) gxC[i] = (byte) (t < 0.08f ? 0 : t < 0.24f ? 1 : t < 0.46f ? 2 : t < 0.64f ? 3 : t < 0.84f ? 4 : 5);
            else gxC[i] = (byte) (t < 0.14f ? 0 : t < 0.38f ? 1 : t < 0.68f ? 2 : t < 0.88f ? 3 : 4);
        }
        gxDepth = new float[(DNX + 1) * (DNY + 1)];
        for (int j = 0; j <= DNY; j++) for (int i = 0; i <= DNX; i++) gxDepth[j * (DNX + 1) + i] = GalaxyTex.depth(i / (float) DNX, j / (float) DNY);
    }

    private static float wrap(double v) {
        return (float) ((v + 0.2) / 1.4 - Math.floor((v + 0.2) / 1.4)) * 1.4f - 0.2f;
    }

    /**
     * 銀河：算出來的銀河貼圖鋪滿畫面，上面三層星，最前面是一群沿著銀河方向慢慢漂流的星點。
     * 視差：貼圖照每個格點的遠近位移（塵埃移得多、夜空移得少），星一層比一層移得多，漂流的星點各有遠近。
     * 連線：兩個星點漂近了就連起來、漂遠了淡掉；連著的線上有光點從一頭跑到另一頭。焦點附近的連線比較亮，
     * 移動焦點的那一下會再亮一下。
     */
    private void galaxy() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        if (gxX == null) seedGalaxy();
        final float many = Math.max(0f, Math.min(1.5f, b.par(0))), size = b.par(1), bright = b.par(2), netA = b.par(3), every = Math.max(1f, b.par(4)), depthAmt = b.par(5);
        if (auxOwner != Backdrop.GALAXY && !galaxyAsked) {
            galaxyAsked = true;
            if (Backdrop.KEEP) {
                galaxyPending = GalaxyTex.build();
            } else {
                final java.io.File dir = b.cacheDir;
                Thread th = new Thread(() -> {
                    long t0 = System.nanoTime();
                    byte[] d = GalaxyTex.load(dir);
                    android.util.Log.i("SnellGlass", "galaxy texture ms=" + (System.nanoTime() - t0) / 1000000);
                    galaxyPending = d;
                }, "galaxy");
                th.setPriority(Thread.MIN_PRIORITY);
                th.start();
            }
        }
        if (galaxyPending != null) {
            b.setAux(galaxyPending, GalaxyTex.W, GalaxyTex.H);
            galaxyPending = null;
            galaxyAsked = false;
            auxOwner = Backdrop.GALAXY;
        }
        final boolean ready = auxOwner == Backdrop.GALAXY;
        final float M = GalaxyTex.MARGIN;
        // 焦點在中央時不位移；往右看，東西往左移。最大位移留在貼圖多出來的邊裡面。
        final float px = -(b.fx - 0.5f) * 2f * depthAmt, py = -(b.fy - 0.5f) * 2f * depthAmt;
        final float driftX = 0.006f * sin(t * 0.019), driftY = 0.005f * sin(t * 0.015 + 1.3);

        for (int i = 0; i < 3; i++) b.auxTint[i] = ready ? bright : 0f;
        b.mode(Backdrop.TEXADD);
        b.vignette(0.46f);
        int first = b.vn;
        for (int j = 0; j <= DNY; j++) {
            for (int i = 0; i <= DNX; i++) {
                float x = W * i / (float) DNX, y = H * j / (float) DNY, d = gxDepth[j * (DNX + 1) + i];
                float sh = 0.005f + 0.024f * d;
                int o = b.vert(x, y, 0.004f, 0.006f, 0.016f, 1f) * Backdrop.VSZ;
                b.va[o + 5] = b.keep(x, y);
                b.va[o + 6] = (i / (float) DNX - px * sh + driftX + M) / (1f + 2f * M);
                b.va[o + 7] = (j / (float) DNY - py * sh * 0.7f + driftY + M) / (1f + 2f * M);
            }
        }
        for (int j = 0; j < DNY; j++) {
            for (int i = 0; i < DNX; i++) {
                int a = first + j * (DNX + 1) + i;
                b.quad(a, a + 1, a + DNX + 2, a + DNX + 1);
            }
        }

        final int farN = Math.min(GFAR, Math.round(GFAR / 1.5f * many)), midN = Math.min(GMID, Math.round(GMID / 1.5f * many));
        final float[] ca = b.ca, cb = b.cb;
        b.mode(Backdrop.SPRITE);
        // 遠的星：跟銀河的恆星雲差不多遠
        float fxs = px * W * 0.012f, fys = py * H * 0.009f;
        for (int i = 0; i < farN; i++) {
            float[] c = GCOL[gxC[i]];
            float a = gxA[i];
            ca[0] = c[0] * a; ca[1] = c[1] * a; ca[2] = c[2] * a; ca[3] = 0f;
            b.dot((gxX[i] + driftX) * W + fxs, (gxY[i] + driftY) * H + fys, 0.85f * size);
        }
        // 中間的星：會閃
        float mxs = px * W * 0.026f, mys = py * H * 0.019f;
        for (int q = 0; q < midN; q++) {
            int i = GFAR + q;
            float[] c = GCOL[gxC[i]];
            float a = gxA[i] * (0.7f + 0.3f * sin(t * (0.6 + 1.4 * h(i, 205)) + i * 1.9));
            ca[0] = c[0] * a; ca[1] = c[1] * a; ca[2] = c[2] * a; ca[3] = 0f;
            b.dot(gxX[i] * W + mxs, gxY[i] * H + mys, (1.1f + 0.5f * h(i, 206)) * size);
        }
        // 近的亮星：柔光、四道星芒
        float nxs = px * W * 0.05f, nys = py * H * 0.036f;
        b.mode(Backdrop.BLEND);
        for (int q = 0; q < GNEAR; q++) {
            int i = GFAR + GMID + q;
            float[] c = GCOL[gxC[i]];
            float big = 0.4f + h(i, 207) + (q < GBIG ? 1.1f : 0f), tw = 0.78f + 0.22f * sin(t * (0.5 + h(i, 208)) + i * 2.3);
            float x = gxX[i] * W + nxs, y = gxY[i] * H + nys, a = gxA[i] * tw;
            b.ringColor(0, c, 0.3f * a, true);
            b.ringColor(1, c, 0.11f * a, true);
            b.ringColor(2, c, 0.03f * a, true);
            b.ringColor(3, c, 0f, true);
            b.disc(x, y, (4f + 4.5f * big) * k * size, 14, 0.3f, 0.62f);
            if (big < 0.9f) continue;                          // 只有最亮的幾顆有星芒
            ca[0] = cb[0] = c[0]; ca[1] = cb[1] = c[1]; ca[2] = cb[2] = c[2]; ca[3] = cb[3] = 0f;
            float len = (5f + 7f * big) * k * size;
            for (int sp = 0; sp < 4; sp++) {
                float ux = Backdrop.COS[sp * 64], uy = Backdrop.SIN[sp * 64], l = sp % 2 == 0 ? len : len * 0.8f;
                b.seg(x, y, x + ux * l, y + uy * l, 1.1f * k * 0.5f + 0.5f, 0.42f * a, 0f);
            }
        }

        // ---- 漂流的星點：沿著銀河的方向（往右上）慢慢流，各自左右擺；出了畫面外一段距離再從另一頭回來
        final float ax = 0.857f, ay = -0.515f, aspect = W / H;
        for (int i = 0; i < GNET; i++) {
            float z = 0.55f + 0.95f * h(i, 43), turn = (h(i, 44) - 0.5f) * 0.9f;
            double v = (0.0045 + 0.0065 * h(i, 45)) * z * t;
            float dx = ax * (float) Math.cos(turn) - ay * (float) Math.sin(turn), dy = ax * (float) Math.sin(turn) + ay * (float) Math.cos(turn);
            float u = wrap(h(i, 41) * 1.4 - 0.2 + dx * v), w = wrap(h(i, 42) * 1.4 - 0.2 + dy * v * aspect);
            float sway = 0.02f * sin(t * (0.11 + 0.1 * h(i, 46)) + i * 1.7) + 0.011f * sin(t * (0.23 + 0.2 * h(i, 47)) + i * 0.9);
            netX[i] = (u - dy * sway) * W + px * W * 0.055f * z;
            netY[i] = (w + dx * sway * aspect) * H + py * H * 0.04f * z;
            netZ[i] = z;
            // 快要繞回去的時候先淡掉，回來再淡入
            float edge = Math.min(Math.min(u + 0.2f, 1.2f - u), Math.min(w + 0.2f, 1.2f - w)) / 0.14f;
            netF[i] = Math.max(0f, Math.min(1f, edge));
        }
        // 連線。焦點附近的比較亮；剛移動焦點的那一下更亮
        final float fpx = (Float.isNaN(b.sfx) ? b.fx : b.sfx) * W, fpy = (Float.isNaN(b.sfx) ? b.fy : b.sfy) * H;
        final float maxD = W * 0.165f, fr2 = (W * 0.24f) * (W * 0.24f), lw = Math.max(1f, 0.55f * k);
        int np = 0;
        ca[0] = cb[0] = NETCOL[0]; ca[1] = cb[1] = NETCOL[1]; ca[2] = cb[2] = NETCOL[2]; ca[3] = cb[3] = 0f;
        for (int i = 0; i < GNET && netA > 0f; i++) {
            if (netF[i] <= 0f) continue;
            for (int j = i + 1; j < GNET; j++) {
                float dx = netX[i] - netX[j], dy = netY[i] - netY[j];
                if (Math.abs(dx) > maxD || Math.abs(dy) > maxD || netF[j] <= 0f) continue;
                float dist = (float) Math.sqrt(dx * dx + dy * dy);
                if (dist > maxD) continue;
                float near = 1f - dist / maxD, mx = (netX[i] + netX[j]) * 0.5f - fpx, my = (netY[i] + netY[j]) * 0.5f - fpy;
                float focus = exp(-(mx * mx + my * my) / fr2);
                float wave = 0.62f + 0.38f * sin(t * 0.45 + (i * 7 + j * 13) * 0.37);
                float a = near * (float) Math.sqrt(near) * netA * wave * netF[i] * netF[j] * (1f - 0.65f * Math.abs(netZ[i] - netZ[j])) * (1f + focus * (1.1f + 1.6f * b.pulse));
                if (a < 0.012f) continue;
                a = Math.min(0.7f, a);
                b.seg(netX[i], netY[i], netX[j], netY[j], lw, a * (0.55f + 0.45f * netZ[i] / 1.5f), a * (0.55f + 0.45f * netZ[j] / 1.5f));
                // 沿線跑的光點：不是每條都有；連得越緊（越亮）的越明顯。後面拖一小段亮線
                if (np < GPULSE && a > 0.03f && h(i * 67 + j, 48) > 0.42f) {
                    boolean back = h(i * 67 + j, 49) > 0.5f;
                    float ph = frac(t * (0.1 + 0.12 * h(i * 67 + j, 50)) + h(i * 67 + j, 55));
                    float f = back ? 1f - ph : ph, f0 = back ? Math.min(1f, f + 0.16f) : Math.max(0f, f - 0.16f);
                    float qx = netX[i] - dx * f, qy = netY[i] - dy * f, pa = Math.min(1f, a * 3.2f) * sin(ph * Math.PI);
                    b.seg(netX[i] - dx * f0, netY[i] - dy * f0, qx, qy, lw, 0f, pa * 0.9f);
                    plX[np] = qx;
                    plY[np] = qy;
                    plA[np++] = pa;
                }
            }
        }
        // 流星：約每 12 秒（可調）有四分之三的機會劃過一道，往左下落
        double mph = t / every;
        int cyc = (int) Math.floor(mph);
        float mu = (float) (mph - cyc) * every;
        if (mu < 0.95f && h(cyc, 51) > 0.25f) {
            float p = mu / 0.95f, x0 = W * (0.3f + 0.65f * h(cyc, 52)), y0 = H * (0.03f + 0.3f * h(cyc, 53));
            float dxs = -W * (0.2f + 0.1f * h(cyc, 54)), dys = H * 0.2f, hx = x0 + dxs * p, hy = y0 + dys * p, ma = 0.8f * sin(p * Math.PI);
            ca[0] = cb[0] = 1f; ca[1] = cb[1] = 0.97f; ca[2] = cb[2] = 0.9f;
            b.seg(hx - dxs * 0.26f, hy - dys * 0.26f, hx, hy, 0.8f * k, 0f, ma);
            if (np < GPULSE) {
                plX[np] = hx;
                plY[np] = hy;
                plA[np++] = ma;
            }
        }

        b.mode(Backdrop.SPRITE);
        // 亮星的核心
        for (int q = 0; q < GNEAR; q++) {
            int i = GFAR + GMID + q;
            float[] c = GCOL[gxC[i]];
            float a = Math.min(1f, gxA[i] * 1.2f);
            ca[0] = (0.5f + 0.5f * c[0]) * a; ca[1] = (0.5f + 0.5f * c[1]) * a; ca[2] = (0.5f + 0.5f * c[2]) * a; ca[3] = 0f;
            b.dot(gxX[i] * W + nxs, gxY[i] * H + nys, (1.4f + 0.9f * h(i, 207) + (q < GBIG ? 1.3f : 0f)) * size);
        }
        // 漂流的星點：近的大一點、亮一點，會閃
        for (int i = 0; i < GNET; i++) {
            if (netF[i] <= 0f) continue;
            float z = netZ[i], tw = netF[i] * (0.5f + 0.3f * z / 1.5f) * (0.72f + 0.28f * sin(t * (0.8 + h(i, 56)) + i));
            ca[0] = (0.5f + 0.5f * NETCOL[0]) * tw; ca[1] = (0.5f + 0.5f * NETCOL[1]) * tw; ca[2] = tw; ca[3] = 0f;
            b.dot(netX[i], netY[i], (0.85f + 0.75f * z) * size);
        }
        // 光點
        for (int i = 0; i < np; i++) {
            float a = plA[i];
            ca[0] = PULSECOL[0] * a; ca[1] = PULSECOL[1] * a; ca[2] = PULSECOL[2] * a; ca[3] = 0f;
            b.dot(plX[i], plY[i], 1.35f * size);
        }
    }

    // ---------------------------------------------------------------- 星雲

    /** 輔助貼圖現在是哪個樣式的（銀河和星雲共用同一張貼圖位置）；-1＝還沒有。 */
    private int auxOwner = -1;
    private volatile byte[] carinaPending;
    private boolean carinaAsked;
    // 三層星：遠（小、多、幾乎不動）、中、近（亮、有光暈和星芒、視差最大）
    private static final int NFAR = 1500, NMID = 640, NNEAR = 36, DNX = 32, DNY = 18;
    private float[] nbX, nbY, nbA, nbDepth;
    private byte[] nbC;
    private static final float[][] STARCOL = {{1f, 0.62f, 0.34f}, {1f, 0.86f, 0.66f}, {1f, 1f, 1f}, {0.72f, 0.84f, 1f}, {0.55f, 0.72f, 1f}};

    private void seedNebula() {
        int n = NFAR + NMID + NNEAR;
        nbX = new float[n];
        nbY = new float[n];
        nbA = new float[n];
        nbC = new byte[n];
        for (int i = 0; i < n; i++) {
            nbX[i] = h(i, 201) * 1.16f - 0.08f;
            nbY[i] = h(i, 202) * 1.16f - 0.08f;
            float m = h(i, 203);
            nbA[i] = i < NFAR ? 0.16f + 0.5f * m * m : i < NFAR + NMID ? 0.4f + 0.55f * m : 0.55f + 0.45f * m;
            float t = h(i, 204);
            nbC[i] = (byte) (t < 0.16f ? 0 : t < 0.36f ? 1 : t < 0.66f ? 2 : t < 0.86f ? 3 : 4);
        }
        // 每個格點的遠近只算一次
        nbDepth = new float[(DNX + 1) * (DNY + 1)];
        for (int j = 0; j <= DNY; j++) for (int i = 0; i <= DNX; i++) nbDepth[j * (DNX + 1) + i] = NebulaTex.depth(i / (float) DNX, j / (float) DNY);
    }

    /**
     * 星雲：一張算出來的彩色星雲貼圖鋪滿畫面，上面三層星。焦點移動時有視差——
     * 貼圖本身照每個格點的遠近位移（近的塵埃邊緣移得多、空腔裡面移得少），所以一張圖也有前後層次；
     * 星星越亮的那一層移得越多。雲另外有極慢的漂移，亮星會閃爍。
     */
    private void nebula() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        if (nbX == null) seedNebula();
        final float many = Math.max(0f, Math.min(1.5f, b.par(0))), size = b.par(1), bright = b.par(2), depthAmt = b.par(3), spike = b.par(4);
        if (auxOwner != Backdrop.NEBULA && !carinaAsked) {
            carinaAsked = true;
            if (Backdrop.KEEP) {
                carinaPending = NebulaTex.build();
            } else {
                final java.io.File dir = b.cacheDir;
                Thread th = new Thread(() -> {
                    long t0 = System.nanoTime();
                    byte[] d = NebulaTex.load(dir);
                    android.util.Log.i("SnellGlass", "nebula texture ms=" + (System.nanoTime() - t0) / 1000000);
                    carinaPending = d;
                }, "nebula2");
                th.setPriority(Thread.MIN_PRIORITY);
                th.start();
            }
        }
        if (carinaPending != null) {
            b.setAux(carinaPending, NebulaTex.W, NebulaTex.H);
            carinaPending = null;
            carinaAsked = false;
            auxOwner = Backdrop.NEBULA;
        }
        final boolean ready = auxOwner == Backdrop.NEBULA;
        final float M = NebulaTex.MARGIN;
        // 焦點在中央時不位移；往右看，東西往左移。最大位移留在貼圖多出來的邊裡面。
        final float px = -(b.fx - 0.5f) * 2f * depthAmt, py = -(b.fy - 0.5f) * 2f * depthAmt;
        final float driftX = 0.006f * sin(t * 0.021), driftY = 0.005f * sin(t * 0.017 + 1.3);

        for (int i = 0; i < 3; i++) b.auxTint[i] = ready ? bright : 0f;
        b.mode(Backdrop.TEXADD);
        b.vignette(0.3f);
        int first = b.vn;
        for (int j = 0; j <= DNY; j++) {
            for (int i = 0; i <= DNX; i++) {
                float x = W * i / (float) DNX, y = H * j / (float) DNY, d = nbDepth[j * (DNX + 1) + i];
                float sh = 0.006f + 0.026f * d;
                int o = b.vert(x, y, 0.004f, 0.006f, 0.016f, 1f) * Backdrop.VSZ;
                b.va[o + 5] = b.keep(x, y);
                b.va[o + 6] = (i / (float) DNX - px * sh + driftX + M) / (1f + 2f * M);
                b.va[o + 7] = (j / (float) DNY - py * sh * 0.7f + driftY + M) / (1f + 2f * M);
            }
        }
        for (int j = 0; j < DNY; j++) {
            for (int i = 0; i < DNX; i++) {
                int a = first + j * (DNX + 1) + i;
                b.quad(a, a + 1, a + DNX + 2, a + DNX + 1);
            }
        }

        final int farN = Math.min(NFAR, Math.round(NFAR / 1.5f * many)), midN = Math.min(NMID, Math.round(NMID / 1.5f * many));
        final float[] ca = b.ca;
        b.mode(Backdrop.SPRITE);
        // 遠的星：跟最遠的雲差不多
        float fxs = px * W * 0.008f, fys = py * H * 0.006f;
        for (int i = 0; i < farN; i++) {
            float[] c = STARCOL[nbC[i]];
            float a = nbA[i];
            ca[0] = c[0] * a; ca[1] = c[1] * a; ca[2] = c[2] * a; ca[3] = 0f;
            b.dot(nbX[i] * W + fxs, nbY[i] * H + fys, 0.85f * size);
        }
        // 中間的星：會閃
        float mxs = px * W * 0.022f, mys = py * H * 0.016f;
        for (int q = 0; q < midN; q++) {
            int i = NFAR + q;
            float[] c = STARCOL[nbC[i]];
            float a = nbA[i] * (0.72f + 0.28f * sin(t * (0.6 + 1.4 * h(i, 205)) + i * 1.9));
            ca[0] = c[0] * a; ca[1] = c[1] * a; ca[2] = c[2] * a; ca[3] = 0f;
            b.dot(nbX[i] * W + mxs, nbY[i] * H + mys, (1.15f + 0.5f * h(i, 206)) * size);
        }
        // 近的亮星：柔光、星芒、核心
        float nxs = px * W * 0.045f, nys = py * H * 0.032f;
        b.mode(Backdrop.BLEND);
        for (int q = 0; q < NNEAR; q++) {
            int i = NFAR + NMID + q;
            float[] c = STARCOL[nbC[i]];
            float big = 0.5f + h(i, 207), tw = 0.8f + 0.2f * sin(t * (0.5 + h(i, 208)) + i * 2.3);
            float x = nbX[i] * W + nxs, y = nbY[i] * H + nys, a = nbA[i] * tw;
            b.ringColor(0, c, 0.34f * a, true);
            b.ringColor(1, c, 0.13f * a, true);
            b.ringColor(2, c, 0.035f * a, true);
            b.ringColor(3, c, 0f, true);
            b.disc(x, y, (5f + 5f * big) * k * size, 14, 0.3f, 0.62f);
            if (spike <= 0f) continue;
            // 六道星芒：兩道長的（直、橫略斜）加四道短的，從中心往外淡掉
            ca[0] = b.cb[0] = c[0]; ca[1] = b.cb[1] = c[1]; ca[2] = b.cb[2] = c[2]; ca[3] = b.cb[3] = 0f;
            float len = (7f + 9f * big) * k * spike * size;
            for (int s = 0; s < 6; s++) {
                double ang = Math.toRadians(s * 60.0 + 30.0);
                float l = (s % 3 == 0 ? 1f : 0.62f) * len, ux = (float) Math.cos(ang), uy = (float) Math.sin(ang);
                b.seg(x, y, x + ux * l, y + uy * l, 1.1f * k * 0.5f + 0.5f, 0.5f * a, 0f);
            }
        }
        b.mode(Backdrop.SPRITE);
        for (int q = 0; q < NNEAR; q++) {
            int i = NFAR + NMID + q;
            float[] c = STARCOL[nbC[i]];
            float a = Math.min(1f, nbA[i] * 1.2f);
            ca[0] = (0.5f + 0.5f * c[0]) * a; ca[1] = (0.5f + 0.5f * c[1]) * a; ca[2] = (0.5f + 0.5f * c[2]) * a; ca[3] = 0f;
            b.dot(nbX[i] * W + nxs, nbY[i] * H + nys, (1.5f + 0.9f * h(i, 207)) * size);
        }
    }

    // ---------------------------------------------------------------- 深海

    private static final float[] RAY_T = {0.42f, 0.46f, 0.5f, 0.5833f, 0.6667f, 0.75f, 0.875f, 1f},
            RAY_A = {0f, 0.5f, 1f, 0.8f, 0.6f, 0.4f, 0.2f, 0f};
    private final float[] glow = new float[7 * 4], shade = new float[4 * 3];

    /** 只有光影：水面透下的體積光、水面附近晃動的柔光、緩慢飄過的陰影、懸浮微粒。 */
    private void deepsea() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        float par = -(b.fx - 0.5f);
        final float rayA = b.par(0), rayW = b.par(1), glowA = b.par(3), shadeA = b.par(4);
        final int motes = Math.max(0, Math.min(100, Math.round(b.par(2))));
        // 水面附近晃動的光：幾團很大的柔光各自漂移、明暗起伏。直接算進底色那一層
        int ng = 0;
        for (int i = 0; i < 7; i++) {
            float a = glowA * (0.45f + 0.55f * sin(t * (0.35 + 0.4 * h(i, 26)) + i * 2.0));
            if (a < 0.01f) continue;
            glow[ng * 4] = (h(i, 21) * 1.3f - 0.15f) * W + 30f * k * sin(t * (0.11 + 0.08 * h(i, 22)) + i) + par * W * 0.06f;
            glow[ng * 4 + 1] = H * 0.14f * h(i, 23) + 5f * k * sin(t * (0.17 + 0.1 * h(i, 24)) + i * 1.3);
            glow[ng * 4 + 2] = (70f + 70f * h(i, 25)) * k;
            glow[ng++ * 4 + 3] = a;
        }
        // 水深：上方透光、往下越深越暗
        c(c0, -14f, 0.75f, 0.2f);
        c(c1, -6f, 0.8f, 0.11f);
        c(c2, 4f, 0.85f, 0.045f);
        c(c3, 10f, 0.85f, 0.018f);
        float[] gc = b.hslV(-12f, 0.35f, 0.82f);
        float gr = gc[0], gg = gc[1], gb = gc[2];
        b.mode(Backdrop.OPAQUE);
        b.vignette(0.34f);
        final int nx = 64, ny = 40;
        int first = b.vn;
        for (int j = 0; j <= ny; j++) {
            float f = j / (float) ny, m;
            float[] p, q;
            if (f < 0.3f) { p = c0; q = c1; m = f / 0.3f; }
            else if (f < 0.7f) { p = c1; q = c2; m = (f - 0.3f) / 0.4f; }
            else { p = c2; q = c3; m = (f - 0.7f) / 0.3f; }
            float r0 = p[0] + (q[0] - p[0]) * m, g0 = p[1] + (q[1] - p[1]) * m, b0 = p[2] + (q[2] - p[2]) * m, y = H * f;
            for (int i = 0; i <= nx; i++) {
                float x = W * i / (float) nx, a = 0f;
                for (int g = 0; g < ng; g++) {
                    float dx = (x - glow[g * 4]) / glow[g * 4 + 2], dy = (y - glow[g * 4 + 1]) / (glow[g * 4 + 2] * 0.45f), d2 = dx * dx + dy * dy;
                    if (d2 < 1f) a += glow[g * 4 + 3] * exp(-4.5f * d2);
                }
                b.vert(x, y, r0 + gr * a, g0 + gg * a, b0 + gb * a, 1f);
            }
        }
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int a = first + j * (nx + 1) + i;
                b.quad(a, a + 1, a + nx + 2, a + nx + 1);
            }
        }

        // 體積光：從水面上方很遠處斜斜灑下的寬光帶，橫向與縱向都柔和漸淡，沒有邊界
        b.mode(Backdrop.BLEND_DITHER);
        float sx = W * 0.5f + (b.fx - 0.5f) * W * 0.05f, sy = -H * 1.1f, len = (H - sy) * 1.25f;
        for (int i = 0; i < 16; i++) {
            float h1 = h(i, 11), h2 = h(i, 12), h3 = h(i, 13), h4 = h(i, 14);
            float deg = (-26f + 52f * (i + h1) / 16f) + 2.2f * sin(t * (0.07 + 0.06 * h2) + i * 1.3);
            double rad = Math.toRadians(deg);
            float dirX = -(float) Math.sin(rad), dirY = (float) Math.cos(rad);
            float w = (18f + 110f * h2 * h2) * k * 0.5f * rayW;
            float flicker = 0.55f + 0.45f * sin(t * (0.25 + 0.45 * h3) + i * 2.7) * sin(t * (0.11 + 0.2 * h4) + i);
            float q = (sx + (H * 0.5f - sy) * dirX / dirY - b.fx * W) / (W * 0.4f);
            float a = (0.07f + 0.17f * (1f - h2) * h3 + 0.07f * exp(-q * q)) * flicker * rayA;
            if (a < 0.012f || !b.room(24, 84)) continue;
            b.colA(-10f + 14f * (h4 - 0.5f), 0.42f, 0.78f, 1f, true);
            int v0 = b.vn;
            for (int r = 0; r < RAY_T.length; r++) {
                float px = sx + dirX * len * RAY_T[r], py = sy + dirY * len * RAY_T[r];
                b.va(px - dirY * w, py + dirX * w, 0f);
                b.va(px, py, RAY_A[r] * a);
                b.va(px + dirY * w, py - dirX * w, 0f);
            }
            for (int r = 0; r < RAY_T.length - 1; r++) {
                int v = v0 + r * 3;
                b.quad(v, v + 1, v + 4, v + 3);
                b.quad(v + 1, v + 2, v + 5, v + 4);
            }
        }

        // 緩慢飄過的陰影（水面的起伏遮住一部分光）：把前面所有頂點的顏色乘暗
        for (int i = 0; i < 4; i++) {
            shade[i * 3] = frac(h(i, 31) + t * 0.006 * (1.0 + h(i, 32))) * W * 1.6f - W * 0.3f;
            shade[i * 3 + 1] = H * (0.15f + 0.35f * h(i, 33));
            shade[i * 3 + 2] = W * (0.18f + 0.12f * h(i, 34));
        }
        final float[] va = b.va;
        for (int v = 0, o = 0; v < b.vn; v++, o += Backdrop.VSZ) {
            float m = 1f;
            for (int i = 0; i < 4; i++) {
                float dx = va[o] - shade[i * 3], dy = va[o + 1] - shade[i * 3 + 1], rr = shade[i * 3 + 2], d2 = (dx * dx + dy * dy) / (rr * rr);
                if (d2 < 1f) m *= 1f - shadeA * exp(-4.5f * d2);
            }
            va[o + 2] *= m; va[o + 3] *= m; va[o + 4] *= m;
        }

        // 懸浮微粒（海雪）：慢慢往下飄；近的大、亮、飄得快、視差大
        b.mode(Backdrop.SPRITE);
        for (int p = 0; p < motes; p++) {
            float d = 0.2f + 0.8f * h(p, 5);
            float x = frac(h(p, 1) + t * 0.004 * (h(p, 6) - 0.5)) * W * 1.2f - W * 0.1f + par * W * 0.12f * d;
            float y = frac(h(p, 2) + t * (0.006 + 0.014 * d)) * (H + 10f * k) - 5f * k;
            b.colA(-8f, 0.3f, 0.8f, 0.1f + 0.28f * d * (1f - y / H * 0.6f), false);
            b.dot(x, y, (0.4f + 1.1f * d) * k);
        }
    }
}
