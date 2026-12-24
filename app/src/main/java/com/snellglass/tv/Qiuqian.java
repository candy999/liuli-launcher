package com.snellglass.tv;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLES20;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;

/**
 * 求籤：廟宇資料（assets/qiuqian.json）與 3D 場景（籤筒、籤、筊杯）。
 *
 * 場景的做法照專案的原則：頂點位置由 CPU 算、GPU 只貼圖打光。木紋、竹紋、紅漆、磨損這些材質先在背景執行緒算成貼圖
 * （電視的 GPU 在片段著色器只有中等精度，雜訊函式算不準），影子用「把模型沿著光的方向壓平到桌面」的方式畫。
 * 整個場景先畫到一張兩倍大的離屏貼圖（縮小後邊緣才不會有鋸齒），沒有東西在動的時候不重畫，只貼那張圖。
 */
final class Qiuqian {
    private Qiuqian() {
    }

    // ------------------------------------------------------------------ 廟宇資料

    static final class Temple {
        String name, deity, city, kind, zero, home, pattern, prefix;
        String textKey;          // 有自寫解讀的廟：assets 裡 qq_<textKey>.json
        String[] suf;
        float lat, lon, km;
        int first, max, need;
        boolean ganzhi, ruleKnown;
        /** 純擲筊：不抽籤、不屬於哪一間廟，只擲筊問事。 */
        boolean tossOnly;
        /** 拋硬幣：跟純擲筊一樣沒有籤筒，托盤上只有一枚金幣。 */
        boolean coin;

        static Temple coin() {
            Temple t = tossOnly();
            t.coin = true;
            t.name = "拋硬幣";
            t.deity = "正面或反面，二選一的時候用";
            return t;
        }

        static Temple tossOnly() {
            Temple t = new Temple();
            t.tossOnly = true;
            t.name = "純擲筊";
            t.deity = "不抽籤，只擲筊問事";
            t.city = t.kind = t.home = t.pattern = "";
            t.need = 1;
            t.first = 1;
            t.ruleKnown = true;
            return t;
        }

        /** 一共幾支（含籤王）。 */
        int total() {
            return suf != null ? suf.length : max;
        }

        /** 廟方官網上這一支籤的頁面。 */
        String url(int n) {
            if (suf != null) return n - first >= 0 && n - first < suf.length ? prefix + suf[n - first] : home;
            return pattern.replace("{N}", String.valueOf(n));
        }

        /** 官網把整套籤放在同一頁（網址裡沒有籤號）：QR 只能連到那一頁，要自己點籤號。 */
        boolean listOnly() {
            return suf == null && pattern != null && !pattern.contains("{N}");
        }

        String lotName(int n) {
            return n == 0 && zero != null ? zero : "第" + zh(n) + "籤";
        }

        /** 六十甲子籤的干支：每個天干六支（甲子、甲寅、甲辰、甲午、甲申、甲戌、乙丑、乙卯…），不是曆法的甲子、乙丑順序。 */
        String ganzhi(int n) {
            if (!ganzhi || n < 1 || n > 60) return "";
            int s = (n - 1) / 6, b = ((n - 1) % 6) * 2 + (s & 1);
            return GZ.substring(s, s + 1) + DZ.substring(b, b + 1);
        }

        String rule() {
            return need == 1 ? "一個聖筊" : "連三聖筊";
        }
    }

    private static final String GZ = "甲乙丙丁戊己庚辛壬癸", DZ = "子丑寅卯辰巳午未申酉戌亥", NUM = "零一二三四五六七八九";

    static String zh(int n) {
        if (n >= 100) return "一百" + (n > 100 ? (n < 110 ? "零" : "") + zh(n - 100) : "");
        if (n <= 10) return n == 10 ? "十" : NUM.substring(n, n + 1);
        if (n < 20) return "十" + NUM.substring(n % 10, n % 10 + 1);
        return NUM.substring(n / 10, n / 10 + 1) + "十" + (n % 10 != 0 ? NUM.substring(n % 10, n % 10 + 1) : "");
    }

    /**
     * 一間廟的籤詩本文與解讀：{"籤號": {"g": 卦名, "p": [四句], "s": [[章節標題, 內文], …]}}。
     * 本文是古籍流傳的籤詩；解讀是我們自己依籤詩寫的，不是廟方的解籤（廟方原文一律用 QR 連到官網）。
     */
    static org.json.JSONObject texts(AssetManager am, String key) {
        if (key == null || key.isEmpty()) return null;
        try (InputStream in = am.open("qq_" + key + ".json")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new org.json.JSONObject(bo.toString("UTF-8"));
        } catch (Exception e) {
            android.util.Log.w("SnellGlass", "qiuqian text " + key, e);
            return null;
        }
    }

    static ArrayList<Temple> load(AssetManager am) {
        ArrayList<Temple> out = new ArrayList<>();
        try (InputStream in = am.open("qiuqian.json")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            JSONArray a = new JSONArray(bo.toString("UTF-8"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Temple t = new Temple();
                t.name = o.getString("n");
                t.deity = o.getString("d");
                t.city = o.getString("c");
                t.kind = o.getString("k");
                t.lat = (float) o.getDouble("la");
                t.lon = (float) o.getDouble("lo");
                t.ganzhi = o.optInt("g") == 1;
                t.need = o.optInt("r", 3);
                t.ruleKnown = o.optInt("rs", 1) == 1;
                t.first = o.optInt("f", 1);
                t.zero = o.optString("z", null);
                t.textKey = o.optString("x", null);
                t.home = o.optString("h", "");
                if (o.has("s")) {
                    t.prefix = o.getString("p");
                    JSONArray s = o.getJSONArray("s");
                    t.suf = new String[s.length()];
                    for (int j = 0; j < t.suf.length; j++) t.suf[j] = s.getString(j);
                } else {
                    t.pattern = o.getString("u");
                    t.max = o.getInt("m");
                }
                out.add(t);
            }
        } catch (Exception e) {
            android.util.Log.w("SnellGlass", "qiuqian.json", e);
        }
        return out;
    }

    /** 依離 (lat, lon) 的距離排序，近的在前面。 */
    static void sort(ArrayList<Temple> list, float lat, float lon) {
        for (Temple t : list) {
            double p1 = Math.toRadians(lat), p2 = Math.toRadians(t.lat), dp = p2 - p1, dl = Math.toRadians(t.lon - lon);
            double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
            t.km = (float) (6371.0 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h)));
        }
        Collections.sort(list, (a, b) -> Float.compare(a.km, b.km));
    }

    // ------------------------------------------------------------------ 矩陣（欄優先；都是「乘在右邊」，不配置新陣列）

    private static void idt(float[] o) {
        for (int i = 0; i < 16; i++) o[i] = i % 5 == 0 ? 1f : 0f;
    }

    private static void trans(float[] o, float x, float y, float z) {
        for (int r = 0; r < 4; r++) o[12 + r] += o[r] * x + o[4 + r] * y + o[8 + r] * z;
    }

    private static void rot(float[] o, int a, int b, float ang) {         // 把第 a、b 兩欄轉一個角度
        float c = (float) Math.cos(ang), s = (float) Math.sin(ang);
        for (int r = 0; r < 4; r++) {
            float p = o[a * 4 + r], q = o[b * 4 + r];
            o[a * 4 + r] = p * c + q * s;
            o[b * 4 + r] = -p * s + q * c;
        }
    }

    private static void rotX(float[] o, float a) {
        rot(o, 1, 2, a);
    }

    private static void rotY(float[] o, float a) {
        rot(o, 2, 0, a);
    }

    private static void rotZ(float[] o, float a) {
        rot(o, 0, 1, a);
    }

    private static void scale(float[] o, float k) {
        for (int i = 0; i < 12; i++) o[i] *= k;
    }

    private static void mul(float[] o, float[] a, float[] b) {
        for (int c = 0; c < 4; c++)
            for (int r = 0; r < 4; r++) {
                float s = 0f;
                for (int k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k];
                o[c * 4 + r] = s;
            }
    }

    private static float len(float x, float y, float z) {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /** 兩個姿勢之間的過渡：位置直接內插，旋轉內插後重新正交化。 */
    private static void blend(float[] o, float[] a, float[] b, float k) {
        if (a == null || k >= 1f) {
            System.arraycopy(b, 0, o, 0, 16);
            return;
        }
        float[] m = new float[16];
        for (int i = 0; i < 16; i++) m[i] = a[i] + (b[i] - a[i]) * k;
        float sc = len(a[0], a[1], a[2]) * (1f - k) + len(b[0], b[1], b[2]) * k;
        float l0 = len(m[0], m[1], m[2]);
        if (l0 < 1e-6f) l0 = 1f;
        float x0 = m[0] / l0, x1 = m[1] / l0, x2 = m[2] / l0, y0 = m[4], y1 = m[5], y2 = m[6];
        float z0 = x1 * y2 - x2 * y1, z1 = x2 * y0 - x0 * y2, z2 = x0 * y1 - x1 * y0, zl = len(z0, z1, z2);
        if (zl < 1e-6f) zl = 1f;
        z0 /= zl;
        z1 /= zl;
        z2 /= zl;
        y0 = z1 * x2 - z2 * x1;
        y1 = z2 * x0 - z0 * x2;
        y2 = z0 * x1 - z1 * x0;
        o[0] = x0 * sc;
        o[1] = x1 * sc;
        o[2] = x2 * sc;
        o[3] = 0f;
        o[4] = y0 * sc;
        o[5] = y1 * sc;
        o[6] = y2 * sc;
        o[7] = 0f;
        o[8] = z0 * sc;
        o[9] = z1 * sc;
        o[10] = z2 * sc;
        o[11] = 0f;
        o[12] = m[12];
        o[13] = m[13];
        o[14] = m[14];
        o[15] = 1f;
    }

    private static float sm(float x) {
        x = Math.min(1f, Math.max(0f, x));
        return x * x * (3f - 2f * x);
    }

    private static float ease(float x) {
        x = 1f - Math.min(1f, Math.max(0f, x));
        return 1f - x * x * x;
    }

    // ------------------------------------------------------------------ 材質貼圖（背景執行緒算）

    private static double fract(double x) {
        return x - Math.floor(x);
    }

    private static double hash(double x, double y) {
        return fract(Math.sin(x * 127.1 + y * 311.7) * 43758.5453);
    }

    /** 平滑雜訊；[px] > 0 時橫向每 px 格重複一次（繞籤筒一圈要接得起來）。 */
    private static double noise(double x, double y, int px) {
        double ix = Math.floor(x), iy = Math.floor(y), fx = x - ix, fy = y - iy;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        double x0 = ix, x1 = ix + 1;
        if (px > 0) {
            x0 = ((ix % px) + px) % px;
            x1 = (x0 + 1) % px;
        }
        double a = hash(x0, iy), b = hash(x1, iy), c = hash(x0, iy + 1), d = hash(x1, iy + 1);
        return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
    }

    private static double noise(double x, double y) {
        return noise(x, y, 0);
    }

    private static double ss(double a, double b, double x) {
        double t = Math.min(1, Math.max(0, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    private static double mix(double a, double b, double k) {
        return a + (b - a) * k;
    }

    /** 存進貼圖：顏色轉成線性再開根號（著色器裡平方回來），第四個值是光澤。 */
    private static void put(ByteBuffer b, double r, double g, double bl, double gloss) {
        b.put((byte) Math.round(255 * Math.pow(Math.min(1, Math.max(0, r)), 1.1)));
        b.put((byte) Math.round(255 * Math.pow(Math.min(1, Math.max(0, g)), 1.1)));
        b.put((byte) Math.round(255 * Math.pow(Math.min(1, Math.max(0, bl)), 1.1)));
        b.put((byte) Math.round(255 * Math.min(1, Math.max(0, gloss / 2.5))));
    }

    // 籤的尺寸：長的方向是 y，底在 y=0，寬的那一面朝 ±z
    static final float SL = 3.0f, SW = 0.082f, SEXT = SL * 0.25f, SD = 0.013f, HL = 0.46f, H0 = SL - HL - 0.16f, T0 = 0.16f, T1 = T0 + 8f * SW / 0.752f;

    /**
     * 一支籤正面的貼圖：燻過的深竹色直紋、籤頭的舊紅漆（邊緣和下緣掉一點漆）；[text] 不是 null 就在下段雷刻直書的籤號。
     * 橫向＝籤寬，縱向＝全長（第 0 列是籤尾）。
     */
    private static ByteBuffer bakeStick(int w, int h, double sid, String text) {
        int mw = 128, mh = 512;
        int[] mask = null;
        if (text != null) {
            Bitmap bm = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            c.drawColor(0xFF000000);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            p.setTextSize(68f);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(0xFFFFFFFF);
            int n = text.length();
            float pitch = Math.min(82f, 440f / Math.max(1, n));
            Paint.FontMetrics fm = p.getFontMetrics();
            for (int pass = 0; pass < 2; pass++) {              // 先畫一圈淡淡的燻痕，再畫筆畫本身
                if (pass == 0) {
                    p.setShadowLayer(8f, 0f, 0f, 0x8CFFFFFF);
                    p.setColor(0xFFFFFFFF);
                } else {
                    p.clearShadowLayer();
                    p.setColor(0xFFFFFFFF);
                }
                for (int i = 0; i < n; i++)
                    c.drawText(text, i, i + 1, mw * 0.5f, 464f - (n - 1 - i) * pitch - (fm.ascent + fm.descent) * 0.5f, p);
            }
            mask = new int[mw * mh];
            bm.getPixels(mask, 0, mw, 0, 0, mw, mh);
            bm.recycle();
        }
        ByteBuffer out = ByteBuffer.allocateDirect(w * h * 4);
        for (int j = 0; j < h; j++) {
            double y = (j + 0.5) / h * SL;
            for (int i = 0; i < w; i++) {
                double x = (i + 0.5) / w * 2 - 1;
                double qx = x + sid * 3.7, qy = y + sid * 1.3;
                double grain = noise(qx * 9, qy * 2.2) * 0.6 + noise(qx * 26, qy * 5) * 0.4;
                double fibre = ss(0.80, 0.97, noise(qx * 34, qy * 3));
                double k0 = (0.80 + 0.32 * grain) * (1 - 0.24 * fibre);
                double r = 0.66 * k0, g = 0.45 * k0, b = 0.19 * k0, gloss = 1.0;
                double dk = ss(0.55, 0.9, noise(qx * 1.5 + 7, qy * 0.9 + 7)) * 0.55;        // 用久了有的地方顏色比較深
                r = mix(r, r * 0.80, dk);
                g = mix(g, g * 0.66, dk);
                b = mix(b, b * 0.50, dk);
                if (y > H0) {                               // 紅漆
                    double edge = ss(0.45, 1.0, Math.abs(x)), low = 1 - ss(0.0, 0.30, y - H0);
                    double n1 = noise(qx * 3, qy * 7) * 0.55 + noise(qx * 9, qy * 22) * 0.30 + noise(qx * 22, qy * 9) * 0.15;
                    double keep = ss(0.0, 0.10, n1 - 0.13 - 0.16 * edge - 0.30 * low * low);
                    double pk = (0.88 + 0.22 * noise(qx * 5 + 3, qy * 11 + 3)) * (1 - 0.22 * fibre);
                    r = mix(r * 0.86, 0.60 * pk, keep);
                    g = mix(g * 0.70, 0.11 * pk, keep);
                    b = mix(b * 0.52, 0.085 * pk, keep);
                    gloss = 0.3 + 0.6 * keep;
                } else if (mask != null && y > T0 && y < T1) {          // 雷刻的字：焦褐色、微凹、邊緣一圈燻痕，不反光
                    double vv = 1 - (y - T0) / (T1 - T0), my = vv * mh - 0.5;
                    int mx = Math.min(mw - 1, i * mw / w), y0 = (int) Math.floor(my);
                    double fy = my - y0;
                    double k = mix(mk(mask, mw, mh, mx, y0), mk(mask, mw, mh, mx, y0 + 1), fy);
                    double kUp = mix(mk(mask, mw, mh, mx, y0 - 3), mk(mask, mw, mh, mx, y0 - 2), fy);
                    double core = ss(0.45, 0.75, k), halo = ss(0.02, 0.40, k) * (1 - core);
                    double bn = 0.80 + 0.45 * noise(x * 100, vv * 400);
                    r = mix(r, r * 0.72, halo * 0.75);
                    g = mix(g, g * 0.58, halo * 0.75);
                    b = mix(b, b * 0.42, halo * 0.75);
                    r = mix(r, 0.23 * bn, core * 0.94);
                    g = mix(g, 0.12 * bn, core * 0.94);
                    b = mix(b, 0.04 * bn, core * 0.94);
                    double em = 1 + 0.30 * (core - ss(0.45, 0.75, kUp));
                    r *= em;
                    g *= em;
                    b *= em;
                    gloss = 1 - core;
                }
                put(out, r, g, b, gloss);
            }
        }
        out.position(0);
        return out;
    }

    private static double mk(int[] m, int w, int h, int x, int y) {
        return ((m[Math.min(h - 1, Math.max(0, y)) * w + x] >> 16) & 255) / 255.0;
    }

    // 筊杯的外形：外弧和內弧各是一段正圓弧，兩頭切平成鈍端。中心在原點，長的方向是 x，鼓的那面朝 +y
    private static final double JH = 0.30, JX = 0.90, JC = 0.96, JO = 0.98, JI = 0.20, JZ = 0.45;
    private static final double RO = (JC * JC + JO * JO) / (2 * JO), RI = (JC * JC + JI * JI) / (2 * JI);
    private static final double JU = 0.92, JV0 = -0.30, JVS = 0.86;       // 貼圖對到模型的範圍：x ±JU、z 由 JV0 起長 JVS

    private static double arc(double x, double r, double sag) {
        return Math.sqrt(Math.max(0, r * r - x * x)) - (r - sag);
    }

    /** 兩個筊杯各兩面的貼圖（一張 2×2 的圖：左邊是鼓的那面、右邊是平的那面；上下是兩個筊）：花梨木紋加上用久的磨損。 */
    private static ByteBuffer bakeJiao(int n) {
        ByteBuffer out = ByteBuffer.allocateDirect(4 * n * n * 4);
        for (int row = 0; row < 2 * n; row++)
            for (int col = 0; col < 2 * n; col++) {
                int ji = row / n, side = col / n;
                double x = ((col % n + 0.5) / n * 2 - 1) * JU, z = (row % n + 0.5) / n * JVS + JV0, uj = ji + 1;
                double jx = Math.min(JX, Math.max(-JX, x)), th = x * 1.25, sd = uj * 7;
                double zo = arc(jx, RO, JO), zi = arc(jx, RI, JI);
                double hw = (zo - zi) * 0.5 * Math.sqrt(Math.max(0, 1 - Math.pow(Math.abs(jx) / JX, 16)));
                double w = (z + JZ - (zo + zi) * 0.5) / Math.max(hw, 0.01);
                double y = -JH / 2;
                if (side == 0) {
                    double sv = Math.min(1, Math.abs(w)), tp = Math.max(0, hw * 2 / (JO - JI));
                    y += JH * (0.65 * Math.sqrt(1 - sv * sv) + 0.35 * (1 - sv)) * Math.pow(tp, 0.6);
                }
                double qx = x * 1.3 + uj * 5, qy = z * 6 + y * 3 + 0.9 * noise(x * 2.2 + uj * 9, z * 2.2 + uj * 9);
                double band = 0.5 + 0.5 * Math.sin(qy * 3.2 + 3 * noise(qx, qy * 0.6));
                double streak = noise(qx * 2, qy * 9) * 0.6 + noise(qx * 5, qy * 26) * 0.4;
                double pore = ss(0.78, 0.95, noise(x * 9, qy * 40));
                double k = band * 0.30 + streak * 0.70, pk = 1 - 0.22 * pore;
                double r = mix(0.44, 0.64, k) * pk, g = mix(0.08, 0.15, k) * pk, b = mix(0.07, 0.11, k) * pk, gloss;
                double dE = Math.min((1 - Math.abs(w)) * hw, JX - Math.abs(x));
                double cnr = ss(0.72, 0.9, Math.abs(x)) * ss(0.45, 1.0, Math.abs(w));
                double sk = 0.86 + 0.24 * streak;
                if (side == 0) {                // 鼓的那面：稜線上一條磨痕、邊緣一圈細細的磨痕
                    double wob = 0.04 * (noise(th * 3, sd) - 0.5), mid = 1 - (x / JX) * (x / JX);
                    double wid = (0.035 + 0.035 * noise(th * 6, sd + 3)) * (0.6 + 1.1 * mid);
                    double l1 = 1 - ss(wid * 0.4, wid, Math.abs(w + wob));
                    double brk = ss(0.22, 0.50, noise(th * 9 + sd, 1));
                    double line = l1 * (0.45 + 0.55 * brk);
                    double rimw = (1 - ss(0.012, 0.045, dE)) * ss(0.30, 0.60, noise(th * 7 + sd, w * 2));
                    line = Math.max(line, Math.max(rimw * 0.8, cnr * (1 - ss(0.02, 0.10, dE)) * 0.9));
                    line = Math.min(1, Math.max(0, line));
                    r = mix(r, mix(r, 0.74 * sk, 0.70), line);
                    g = mix(g, mix(g, 0.50 * sk, 0.70), line);
                    b = mix(b, mix(b, 0.36 * sk, 0.70), line);
                    gloss = 1.9 * (1 - 0.85 * line);
                } else {                        // 平的那面：磨霧了、顏色淺一階，邊緣一圈磨得最多，有細刮痕
                    double worn = ss(0.25, 0.75, noise(x * 2.6 + sd, z * 2.6 + sd) * 0.65 + noise(x * 8 + sd, z * 8 + sd) * 0.35);
                    double rw = 0.10 + 0.07 * noise(th * 5, sd);
                    double ring = Math.max(1 - ss(rw * 0.35, rw, dE), cnr * (1 - ss(0.10, 0.24, dE)));
                    double wk = Math.min(1, 0.22 + 0.38 * worn);
                    r = mix(r * 1.10, mix(r, 0.76 * sk, 0.62), wk);
                    g = mix(g * 1.10, mix(g, 0.53 * sk, 0.62), wk);
                    b = mix(b * 1.10, mix(b, 0.38 * sk, 0.62), wk);
                    double s2 = 0.88 + 0.22 * streak;
                    r = mix(r, 0.80 * s2, ring * 0.85);
                    g = mix(g, 0.58 * s2, ring * 0.85);
                    b = mix(b, 0.42 * s2, ring * 0.85);
                    double sc = ss(0.80, 0.95, noise((x * 0.8 + z) * 70, (x - z * 0.8) * 2.2 + sd)) * 0.5;
                    r = mix(r, r * 1.25 + 0.03, sc);
                    g = mix(g, g * 1.25 + 0.03, sc);
                    b = mix(b, b * 1.25 + 0.03, sc);
                    gloss = 0.2;
                }
                put(out, r, g, b, gloss);
            }
        out.position(0);
        return out;
    }

    private static final float TH2 = 1.75f, TRB = 0.57f;

    /** 籤筒的直向木紋（只存明暗，顏色由模型給）：橫向繞筒身一圈，最上面 8 列是不帶木紋的（給銅線用）。 */
    private static ByteBuffer bakeTube(int w, int h) {
        ByteBuffer out = ByteBuffer.allocateDirect(w * h * 4);
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++) {
                double f = 1, gloss = 2.2;
                if (j >= 8) {
                    double u = (i + 0.5) / w, y = (j - 8) / (double) (h - 9) * TH2;
                    double g = noise(u * 57, y * 1.6, 57) * 0.55 + noise(u * 188, y * 4.0, 188) * 0.45;
                    f = (0.78 + 0.42 * g) * (1 - 0.25 * ss(0.80, 0.95, noise(u * 276, y * 2.5, 276)));
                    gloss = 1.3;
                }
                put(out, f / 1.25, f / 1.25, f / 1.25, gloss);
            }
        out.position(0);
        return out;
    }

    // ------------------------------------------------------------------ 模型（每個頂點 13 個數：位置 3、法線 3、貼圖座標 2、顏色 3、環境光遮蔽 1、主光照到多少 1）

    private static final int VS = 13;

    private static final class Buf {
        float[] a = new float[4096];
        int n;

        void v(double x, double y, double z, double nx, double ny, double nz, double u, double v, double r, double g, double b, double ao) {
            if (n + VS > a.length) a = java.util.Arrays.copyOf(a, a.length * 2);
            a[n++] = (float) x;
            a[n++] = (float) y;
            a[n++] = (float) z;
            a[n++] = (float) nx;
            a[n++] = (float) ny;
            a[n++] = (float) nz;
            a[n++] = (float) u;
            a[n++] = (float) v;
            a[n++] = (float) r;
            a[n++] = (float) g;
            a[n++] = (float) b;
            a[n++] = (float) ao;
            a[n++] = 1f;
        }

        /** 把最後加進來的四個頂點（一個四邊形的四個角）改成兩個三角形。 */
        void quad() {
            if (n + VS * 2 > a.length) a = java.util.Arrays.copyOf(a, a.length * 2);
            int q = n - VS * 4;
            float[] t = java.util.Arrays.copyOfRange(a, q, n);
            int[] ord = {0, 1, 2, 0, 2, 3};
            for (int i = 0; i < 6; i++) System.arraycopy(t, ord[i] * VS, a, q + i * VS, VS);
            n = q + VS * 6;
        }

        float[] done() {
            return java.util.Arrays.copyOf(a, n);
        }
    }

    private static double cut(double u, double c, double hw, double dep) {
        return dep * Math.max(0, 1 - Math.abs(u - c) / hw);
    }

    /** 葫蘆頭的輪廓：在同一片竹片兩側削出兩道缺口，兩個肚子一樣大，頂端收成葫蘆口。 */
    private static double gourd(double u) {
        double r = 1 - cut(u, 0.07, 0.07, 0.40) - cut(u, 0.52, 0.08, 0.42);
        double v = u < 0.52 ? (u - 0.07) / 0.45 : (u - 0.52) / 0.48;
        r -= 0.06 * (1 - Math.sin(Math.min(1, Math.max(0, v)) * Math.PI));
        if (u > 0.76) {
            double k = (u - 0.76) / 0.24;
            r = Math.min(r, k < 0.62 ? 0.36 + 0.64 * Math.sqrt(1 - (k / 0.62) * (k / 0.62)) : 0.36 + 0.16 * sm((float) ((k - 0.62) / 0.30)));
        }
        return r;
    }

    /** 籤：[head] 籤頭分幾段、[body] 中間的竹身分幾段、[edgeFrom] 多高以上才做側邊（筒裡那一把只做露出筒口的部分，省頂點）。 */
    private static float[] stickMesh(int head, int body, double edgeFrom) {
        Buf o = new Buf();
        ArrayList<double[]> prof = new ArrayList<>();
        double w = SW;
        prof.add(new double[]{0, w * 0.86});
        prof.add(new double[]{T0, w});
        for (int i = 0; i <= body; i++) prof.add(new double[]{T1 + (H0 - T1) * i / body, w});
        prof.add(new double[]{SL - HL, w});
        for (int i = 1; i <= head; i++) prof.add(new double[]{SL - HL + HL * i / (double) head, w * gourd(i / (double) head)});
        for (int i = 0; i + 1 < prof.size(); i++) {
            double y0 = prof.get(i)[0], w0 = prof.get(i)[1], y1 = prof.get(i + 1)[0], w1 = prof.get(i + 1)[1];
            double a0 = mix(0.30, 1.0, ss(SL - 1.9, SL - 0.9, y0)), a1 = mix(0.30, 1.0, ss(SL - 1.9, SL - 0.9, y1));
            for (int sg = 1; sg >= -1; sg -= 2) {
                double z = sg * SD;
                o.v(-w0 * sg, y0, z, 0, 0, sg, 0.5 - w0 / w * 0.5, y0 / SL, 1, 1, 1, a0);
                o.v(w0 * sg, y0, z, 0, 0, sg, 0.5 + w0 / w * 0.5, y0 / SL, 1, 1, 1, a0);
                o.v(w1 * sg, y1, z, 0, 0, sg, 0.5 + w1 / w * 0.5, y1 / SL, 1, 1, 1, a1);
                o.v(-w1 * sg, y1, z, 0, 0, sg, 0.5 - w1 / w * 0.5, y1 / SL, 1, 1, 1, a1);
                o.quad();
                if (y1 <= edgeFrom) continue;
                double len = Math.hypot(y1 - y0, w1 - w0), nx = sg * (y1 - y0) / len, ny = -(w1 - w0) / len, c = y1 > H0 + 0.001 ? 1.0 : 0.58;
                double u0 = 0.5 + sg * w0 / w * 0.47, u1 = 0.5 + sg * w1 / w * 0.47;
                o.v(sg * w0, y0, SD, nx, ny, 0, u0, y0 / SL, c, c, c, a0);
                o.v(sg * w0, y0, -SD, nx, ny, 0, u0, y0 / SL, c, c, c, a0);
                o.v(sg * w1, y1, -SD, nx, ny, 0, u1, y1 / SL, c, c, c, a1);
                o.v(sg * w1, y1, SD, nx, ny, 0, u1, y1 / SL, c, c, c, a1);
                o.quad();
            }
        }
        if (edgeFrom < SL) {                    // 平切的頂面
            double wt = prof.get(prof.size() - 1)[1], u0 = 0.5 - wt / w * 0.4, u1 = 0.5 + wt / w * 0.4;
            o.v(-wt, SL, SD, 0, 1, 0, u0, 0.995, 1, 1, 1, 1);
            o.v(wt, SL, SD, 0, 1, 0, u1, 0.995, 1, 1, 1, 1);
            o.v(wt, SL, -SD, 0, 1, 0, u1, 0.995, 1, 1, 1, 1);
            o.v(-wt, SL, -SD, 0, 1, 0, u0, 0.995, 1, 1, 1, 1);
            o.quad();
        }
        return o.done();
    }

    private static float[] jiaoMesh(final int NU, final int NV) {
        double[][][] top = new double[NU + 1][NV + 1][], nor = new double[NU + 1][NV + 1][];
        for (int i = 0; i <= NU; i++)
            for (int j = 0; j <= NV; j++) {
                double u = i / (double) NU * 2 - 1, v = j / (double) NV, x = JX * Math.sin(u * Math.PI / 2);
                double zo = arc(x, RO, JO), zi = arc(x, RI, JI), half = (zo - zi) / 2 * Math.sqrt(Math.max(0, 1 - Math.pow(Math.abs(x) / JX, 16)));
                double tp = Math.max(0, half * 2 / (JO - JI)), sv = Math.abs(2 * v - 1);
                double h = JH * (0.65 * Math.sqrt(Math.max(0, 1 - sv * sv)) + 0.35 * (1 - sv)) * Math.pow(tp, 0.6);
                top[i][j] = new double[]{x, h, (zo + zi) / 2 + (2 * v - 1) * half - JZ};
            }
        for (int i = 0; i <= NU; i++)
            for (int j = 0; j <= NV; j++) {
                double[] a = top[Math.min(NU, i + 1)][j], b = top[Math.max(0, i - 1)][j], c = top[i][Math.min(NV, j + 1)], d = top[i][Math.max(0, j - 1)];
                double e10 = a[0] - b[0], e11 = a[1] - b[1], e12 = a[2] - b[2], e20 = c[0] - d[0], e21 = c[1] - d[1], e22 = c[2] - d[2];
                double n0 = e21 * e12 - e22 * e11, n1 = e22 * e10 - e20 * e12, n2 = e20 * e11 - e21 * e10, l = Math.sqrt(n0 * n0 + n1 * n1 + n2 * n2);
                if (l < 1e-9) {
                    n0 = 0;
                    n1 = 1;
                    n2 = 0;
                    l = 1;
                }
                if (n1 < 0) l = -l;
                nor[i][j] = new double[]{n0 / l, n1 / l, n2 / l};
            }
        Buf o = new Buf();
        int[][] cs = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        for (int i = 0; i < NU; i++)
            for (int j = 0; j < NV; j++)
                for (int side = 0; side < 2; side++) {
                    for (int k = 0; k < 4; k++) {
                        int[] cc = cs[side == 0 ? k : 3 - k];
                        double[] p = top[i + cc[0]][j + cc[1]], n = nor[i + cc[0]][j + cc[1]];
                        double tu = Math.min(0.99, Math.max(0.01, p[0] / JU * 0.5 + 0.5)), tv = Math.min(0.99, Math.max(0.01, (p[2] - JV0) / JVS));
                        if (side == 0) o.v(p[0], p[1] - JH / 2, p[2], n[0], n[1], n[2], tu * 0.5, tv, 1, 1, 1, 1);
                        else o.v(p[0], -JH / 2, p[2], 0, -1, 0, 0.5 + tu * 0.5, tv, 1, 1, 1, 1);
                    }
                    o.quad();
                }
        return o.done();
    }

    private static double lin(double c) {
        return Math.pow(c, 2.2) * 1.634;          // 1.634＝1.25 的 2.2 次方：木紋貼圖存的時候除過 1.25
    }

    /** 籤筒：車出來的圓木筒，筒身筆直；底下一圈底座、筒口一圈略厚的口沿，上下各一道細銅線。底在 y=0。 */
    /** 只拿來畫影子的籤筒：一個有上蓋的圓柱。 */
    private static float[] tubeShadowMesh() {
        Buf o = new Buf();
        final int N = 16;
        final double R = 0.645;
        for (int i = 0; i < N; i++) {
            double a0 = i * 2 * Math.PI / N, a1 = (i + 1) * 2 * Math.PI / N;
            double x0 = R * Math.cos(a0), z0 = R * Math.sin(a0), x1 = R * Math.cos(a1), z1 = R * Math.sin(a1);
            o.v(x0, 0, z0, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.v(x1, 0, z1, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.v(x1, TH2, z1, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.v(x0, TH2, z0, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.quad();
            o.v(0, TH2, 0, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.v(x0, TH2, z0, 0, 1, 0, 0, 0, 1, 1, 1, 1);
            o.v(x1, TH2, z1, 0, 1, 0, 0, 0, 1, 1, 1, 1);
        }
        return o.done();
    }

    private static float[] tubeMesh() {
        Buf o = new Buf();
        final int N = 40;
        double[] BODY = {0.36, 0.19, 0.10}, DARK = {0.22, 0.11, 0.06}, IN = {0.10, 0.05, 0.03}, GOLD = {0.72, 0.55, 0.24};
        Object[][] prof = {{0.0, 0.60, DARK}, {0.03, 0.645, DARK}, {0.13, 0.645, DARK}, {0.17, 0.60, DARK}, {0.19, 0.58, GOLD}, {0.215, 0.58, GOLD}, {0.23, (double) TRB, BODY},
                {TH2 - 0.20, (double) TRB, BODY}, {TH2 - 0.185, 0.58, GOLD}, {TH2 - 0.16, 0.58, GOLD}, {TH2 - 0.145, 0.595, DARK}, {TH2 - 0.03, 0.605, DARK}, {(double) TH2, 0.585, DARK}};
        final double RIN = 0.50, GV = 4.0 / 128;
        for (int i = 0; i < N; i++) {
            double a = i / (double) N * 6.2832, b = (i + 1) / (double) N * 6.2832, ca = Math.cos(a), sa = Math.sin(a), cb = Math.cos(b), sb = Math.sin(b);
            double ua = i / (double) N, ub = (i + 1) / (double) N;
            for (int k = 0; k + 1 < prof.length; k++) {
                double y0 = ((Number) prof[k][0]).doubleValue(), r0 = ((Number) prof[k][1]).doubleValue(), y1 = ((Number) prof[k + 1][0]).doubleValue(), r1 = ((Number) prof[k + 1][1]).doubleValue();
                double[] col = (double[]) prof[k + 1][2];
                double len = Math.hypot(y1 - y0, r1 - r0), nr = (y1 - y0) / len, ny = -(r1 - r0) / len;
                double v0 = col == GOLD ? GV : wv(y0), v1 = col == GOLD ? GV : wv(y1), cr = lin(col[0]), cg = lin(col[1]), cbb = lin(col[2]);
                o.v(r0 * ca, y0, r0 * sa, nr * ca, ny, nr * sa, ua, v0, cr, cg, cbb, 1);
                o.v(r0 * cb, y0, r0 * sb, nr * cb, ny, nr * sb, ub, v0, cr, cg, cbb, 1);
                o.v(r1 * cb, y1, r1 * sb, nr * cb, ny, nr * sb, ub, v1, cr, cg, cbb, 1);
                o.v(r1 * ca, y1, r1 * sa, nr * ca, ny, nr * sa, ua, v1, cr, cg, cbb, 1);
                o.quad();
            }
            double ir = lin(IN[0]), ig = lin(IN[1]), ib = lin(IN[2]), dr = lin(DARK[0]), dg = lin(DARK[1]), db = lin(DARK[2]);
            o.v(RIN * cb, 0.06, RIN * sb, -cb, 0, -sb, ub, wv(0.06), ir, ig, ib, 0.5);
            o.v(RIN * ca, 0.06, RIN * sa, -ca, 0, -sa, ua, wv(0.06), ir, ig, ib, 0.5);
            o.v(RIN * ca, TH2, RIN * sa, -ca, 0, -sa, ua, wv(TH2), ir, ig, ib, 0.9);
            o.v(RIN * cb, TH2, RIN * sb, -cb, 0, -sb, ub, wv(TH2), ir, ig, ib, 0.9);
            o.quad();
            o.v(0.585 * ca, TH2, 0.585 * sa, 0, 1, 0, ua, wv(TH2), dr, dg, db, 1);
            o.v(0.585 * cb, TH2, 0.585 * sb, 0, 1, 0, ub, wv(TH2), dr, dg, db, 1);
            o.v(RIN * cb, TH2, RIN * sb, 0, 1, 0, ub, wv(TH2 - 0.1), dr, dg, db, 1);
            o.v(RIN * ca, TH2, RIN * sa, 0, 1, 0, ua, wv(TH2 - 0.1), dr, dg, db, 1);
            o.quad();
            o.v(0, 0.06, 0, 0, 1, 0, ua, wv(0.5), ir, ig, ib, 0.4);
            o.v(RIN * cb, 0.06, RIN * sb, 0, 1, 0, ub, wv(0.06), ir, ig, ib, 0.4);
            o.v(RIN * ca, 0.06, RIN * sa, 0, 1, 0, ua, wv(0.06), ir, ig, ib, 0.4);
        }
        return o.done();
    }

    private static double wv(double y) {
        return (8.5 + y / TH2 * 118.5) / 128;
    }

    /** 玻璃托盤：圓角矩形，中間淡淡一層、靠邊一圈亮一點的邊。亮度放在每個頂點的最後一個數，著色器直接拿來用。 */
    private static float[] floorMesh() {
        Buf o = new Buf();
        final double cx = 0, cz = 0.35, hx = 2.6, hz = 2.5, rad = 0.55;
        final int seg = 10, n = seg * 4 + 4;
        double[] off = {-rad, -0.075, -0.03, 0.0, 0.02}, lum = {0.075, 0.075, 0.175, 0.09, 0.0};       // 由裡到外幾圈：離邊緣多遠、多亮
        double[][][] ring = new double[off.length][n + 1][];
        for (int k = 0; k < off.length; k++)
            for (int i = 0; i <= n; i++) {
                int c = (i % n) / (seg + 1);
                double a = (c + ((i % n) % (seg + 1)) / (double) seg) * Math.PI / 2, r = rad + off[k];
                double sx = c == 0 || c == 3 ? 1 : -1, sz = c < 2 ? 1 : -1;
                ring[k][i] = new double[]{cx + sx * (hx - rad) + r * Math.cos(a), cz + sz * (hz - rad) + r * Math.sin(a)};
            }
        for (int i = 0; i < n; i++) {
            o.v(cx, 0, cz, 0, 1, 0, 0, 0, 1, 1, 1, lum[0]);
            o.v(ring[0][i][0], 0, ring[0][i][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[0]);
            o.v(ring[0][i + 1][0], 0, ring[0][i + 1][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[0]);
            for (int k = 0; k + 1 < off.length; k++) {
                o.v(ring[k][i][0], 0, ring[k][i][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[k]);
                o.v(ring[k][i + 1][0], 0, ring[k][i + 1][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[k]);
                o.v(ring[k + 1][i + 1][0], 0, ring[k + 1][i + 1][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[k + 1]);
                o.v(ring[k + 1][i][0], 0, ring[k + 1][i][1], 0, 1, 0, 0, 0, 1, 1, 1, lum[k + 1]);
                o.quad();
            }
        }
        return o.done();
    }

    // ------------------------------------------------------------------ 算好的東西（整個程式共用一份，第一次開求籤頁才算）

    private static final class Baked {
        float[] stickHi, stickMid, stickLo, jiao, jiaoLo, tube, tubeLo, floor, coin, coinLo;
        ByteBuffer stickTex, jiaoTex, tubeTex, coinTex;
    }

    private static final int COIN_N = 512;          // 金幣一面的貼圖邊長
    private static volatile Baked baked;
    private static boolean baking;

    private static synchronized void bake() {
        if (baked != null || baking) return;
        baking = true;
        Thread t = new Thread(() -> {
            Baked b = new Baked();
            b.stickHi = stickMesh(40, 6, -1);
            b.stickMid = stickMesh(12, 1, 1.4);      // 筒裡那一把：有厚度（側邊），不然斜著看是一片片的薄紙
            b.stickLo = stickMesh(10, 2, 99);          // 只拿來畫影子
            b.jiao = jiaoMesh(36, 10);
            b.jiaoLo = jiaoMesh(12, 3);          // 影子用的：影子要畫四遍，用完整的模型太慢
            b.tubeLo = tubeShadowMesh();
            b.tube = tubeMesh();
            b.floor = floorMesh();
            b.stickTex = bakeStick(64, 512, 12, null);
            b.tubeTex = bakeTube(256, 128);
            b.jiaoTex = bakeJiao(256);
            b.coin = Coin.mesh(72, VS);
            b.coinLo = Coin.mesh(24, VS);
            b.coinTex = Coin.bake(COIN_N);
            baked = b;
        }, "qiuqian-bake");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    // ------------------------------------------------------------------ 場景

    private static final String VSRC = "attribute vec3 aPos;attribute vec3 aNor;attribute vec2 aUV;attribute vec3 aCol;attribute float aAo;attribute float aSh;"
            + "uniform mat4 uVP;uniform mat4 uM;uniform vec3 uExt;uniform vec4 uUV;uniform vec3 uTint;uniform vec2 uShade;uniform vec3 uEye;uniform mediump vec3 uLight;"
            + "varying vec3 vN;varying vec3 vV;varying vec3 vH;varying vec2 vUV;varying vec3 vC;varying vec2 vS;"
            + "void main(){vec3 p=aPos;p.y+=uExt.x*clamp((aPos.y-uExt.y)/(uExt.z-uExt.y),0.0,1.0);"
            + "vec4 w=uM*vec4(p,1.0);vV=normalize(uEye-w.xyz);vH=normalize(uLight+vV);vN=(uM*vec4(aNor,0.0)).xyz;vUV=aUV*uUV.xy+uUV.zw;vC=aCol*uTint;"
            + "vS=vec2(aAo*mix(0.45,1.0,smoothstep(0.0,0.30,w.y)),uShade.x*aSh*smoothstep(uShade.y-0.25,uShade.y+0.15,w.y));"
            + "gl_Position=uVP*w;}";
    private static final String FSRC = "precision mediump float;"
            + "varying vec3 vN;varying vec3 vV;varying vec3 vH;varying vec2 vUV;varying vec3 vC;varying vec2 vS;"
            + "uniform sampler2D uTex;uniform vec3 uLight;"
            + "void main(){vec3 n=normalize(vN);vec3 v=vV;if(dot(n,v)<0.0)n=-n;"
            + "vec4 t=texture2D(uTex,vUV);vec3 alb=t.rgb*t.rgb*vC;float gloss=t.a*2.5;"
            + "float ndl=dot(n,uLight);float shd=vS.y*smoothstep(-0.05,0.15,ndl);"
            + "vec3 key=vec3(2.0,1.86,1.64);vec3 sky=vec3(0.25,0.28,0.34);vec3 bounce=vec3(0.135,0.099,0.072);"
            + "vec3 c=alb*(mix(bounce,sky,n.y*0.5+0.5)*vS.x+key*(max(ndl,0.0)*shd));"
            + "vec3 hv=vH;float f1=clamp(1.0-dot(n,v),0.0,1.0);float f2=f1*f1;float fres=0.04+0.96*f2*f2*f1;"
            + "float shin=mix(18.0,90.0,clamp(gloss*0.5,0.0,1.0));"
            + "c+=key*(fres*pow(max(dot(n,hv),0.0),shin)*(shin+8.0)/25.0*shd*min(gloss,1.6)*0.9);"
            + "c+=sky*(fres*0.30*vS.x*min(gloss,1.5));"
            + "c=c/(1.0+c)*1.18;c=sqrt(c)*(1.08-0.08*c);gl_FragColor=vec4(c,1.0);}";
    private static final String VFLAT = "attribute vec3 aPos;attribute float aG;uniform mat4 uVP;uniform mat4 uM;uniform vec3 uExt;uniform vec3 uL;varying vec2 vXZ;varying float vG;"
            + "void main(){vec3 p=aPos;p.y+=uExt.x*clamp((aPos.y-uExt.y)/(uExt.z-uExt.y),0.0,1.0);"
            + "vec4 w=uM*vec4(p,1.0);if(uL.y>0.0){w.xyz-=uL*(max(w.y-0.004,0.0)/uL.y);}vXZ=w.xz;vG=aG;gl_Position=uVP*w;}";
    // 影子那一趟：只記「這個像素有沒有被擋到」
    private static final String FFLAT = "precision mediump float;void main(){gl_FragColor=vec4(1.0);}";
    // 托盤：自己淡淡一層亮，底下墊著模糊過的影子（影子貼圖用「直接畫到螢幕」的那個投影去對位置）
    private static final String VTRAY = "attribute vec3 aPos;attribute float aG;uniform mat4 uVP;uniform mat4 uSVP;varying float vG;varying vec3 vQ;"
            + "void main(){vec4 p=vec4(aPos,1.0);vG=aG;vec4 q=uSVP*p;vQ=q.xyw;gl_Position=uVP*p;}";
    private static final String FTRAY = "precision mediump float;varying float vG;varying vec3 vQ;uniform sampler2D uS;uniform float uA;"
            + "void main(){float a=uA*texture2D(uS,vQ.xy/vQ.z*0.5+0.5).a;gl_FragColor=vec4(vec3(vG*(1.0-a)),1.0-(1.0-vG)*(1.0-a));}";
    // 高斯模糊：九個取樣點（中間 4、上下左右各 2、四角各 1，除以 16），位置在頂點那邊先算好
    private static final String VBLUR = "attribute vec2 aPos;uniform vec2 uT;varying vec2 v0;varying vec4 v1;varying vec4 v2;varying vec4 v3;varying vec4 v4;"
            + "void main(){vec2 c=aPos*0.5+0.5;v0=c;v1=vec4(c+vec2(uT.x,0.0),c-vec2(uT.x,0.0));v2=vec4(c+vec2(0.0,uT.y),c-vec2(0.0,uT.y));"
            + "v3=vec4(c+uT,c-uT);v4=vec4(c+vec2(uT.x,-uT.y),c+vec2(-uT.x,uT.y));gl_Position=vec4(aPos,0.0,1.0);}";
    private static final String FBLUR = "precision mediump float;uniform sampler2D uS;varying vec2 v0;varying vec4 v1;varying vec4 v2;varying vec4 v3;varying vec4 v4;"
            + "void main(){float a=texture2D(uS,v0).a*0.25"
            + "+(texture2D(uS,v1.xy).a+texture2D(uS,v1.zw).a+texture2D(uS,v2.xy).a+texture2D(uS,v2.zw).a)*0.125"
            + "+(texture2D(uS,v3.xy).a+texture2D(uS,v3.zw).a+texture2D(uS,v4.xy).a+texture2D(uS,v4.zw).a)*0.0625;gl_FragColor=vec4(a);}";

    static final int INTRO = 0, SHAKE = 1, DRAWN = 2, TOSS = 3, TOSSED = 4, DONE = 5;
    static final int HOLY = 0, LAUGH = 1, YIN = 2;

    static final class Scene {
        // 流程
        int phase = INTRO, lot, holy, res;
        float t = 9f;
        private boolean ret;
        Temple temple;
        /** 階段自己往下走的時候（搖完、筊落地）叫一下，畫面上的字要跟著換。 */
        Runnable changed;
        private final Random rnd = new java.security.SecureRandom();

        // 動畫常數（和網頁原型同一組）
        private static final float RISE = 2.0f, RET = 1.25f, LIFT = 0.5f, GRAV = 18f;
        private static final float CYC = 1.08f, UP = 0.40f, HOLD = 0.13f, LH = 0.46f, GR = 34f, STAY = 0.36f, SHAKE_T = CYC * 3 + 0.5f, JS = 0.62f;
        private static final int NC = 3, PICK = 5, NS = 60;

        // 筒裡的六十支：擠成一把，寬面大致朝外、各自微微外傾
        private final float[] sa = new float[NS], sr = new float[NS], slean = new float[NS], stw = new float[NS], sdy = new float[NS], shh = new float[NS], sdelay = new float[NS], stint = new float[NS], sshade = new float[NS];
        private final float[][] sM = new float[NS][16];
        private final float[] tubeM = new float[16], pickM = new float[16], pickPrev = new float[16], tmp = new float[16], tmp2 = new float[16];
        private boolean pickHas;
        private float pickExt;
        private final float[][] jM = new float[2][16], jPrev = new float[2][16];
        private final boolean[] jHas = new boolean[2];
        // 筊杯各自記住現在躺著的樣子，下一次擲是從這裡拿起來
        private final float[] jx = {-1.75f, -1.05f}, jz = {2.25f, 2.25f}, jyaw = {1.45f, 4.55f};
        private final boolean[] jflat = {false, true};
        // 這一次擲：兩個筊各自的位置、速度、翻面的角度與轉速（真的照重力算，落地會彈、會晃；空中可以再被撥上去）
        private final float[] bx = new float[2], by = new float[2], bz = new float[2], bvx = new float[2], bvy = new float[2], bvz = new float[2];
        private final float[] bphi = new float[2], bw = new float[2], byaw = new float[2], bwyaw = new float[2], bphiS = new float[2], bphiT = new float[2], bst = new float[2];
        private final boolean[] bdone = new boolean[2];
        private boolean launched, forceHoly;
        // 拋硬幣
        private final Coin.Body coin = new Coin.Body();
        private final float[] coinM = new float[16];
        private static final float COIN_Z = 0.55f;          // 金幣落在托盤的哪裡（前後）
        private GlassRenderer.Prog coinP;

        // GL
        private int epoch = -1, bw0, bh0;
        private boolean hiEver;
        private final int[] fbo = new int[2], rbo = new int[2];
        private int uTintL, uShadeL, uUVL;
        private GlassRenderer.Prog prog, flat;
        // 兩張離屏貼圖：0＝跟畫面一樣大（動的時候用，快）、1＝兩倍大（停下來以後畫一次，縮小後邊緣是平滑的）
        private final GlassRenderer.Tex[] target = {new GlassRenderer.Tex(), new GlassRenderer.Tex()};
        private final int[] vbo = new int[13], vn = new int[13], texId = new int[5];
        // 影子：畫在一張小貼圖上（0＝剛畫好的、1＝模糊過的），托盤畫的時候把它墊在底下
        private static final int SDIV = 4;
        private final int[] sFbo = new int[2], sTex = new int[2];
        private int sw, sh;
        private GlassRenderer.Prog trayP, blurP;
        // 筒裡的五十九支合成一批、一次畫完（一支一支畫，光是呼叫 GPU 的次數就拖慢了）：位置由 CPU 乘好。只有搖籤那幾秒每格重算
        private float[] batchC, batchS;
        private FloatBuffer batchCB, batchSB;
        private boolean batchStale = true, orderOk;
        private final int[] order = new int[NS];
        private final float[] odist = new float[NS];
        private boolean dirty = true, pickReady, hiDone;
        private volatile ByteBuffer pickPending;
        private volatile int pickSeq;
        private final float[] vp = new float[16], proj = new float[16], view = new float[16];
        private static final float[] EYE = {0f, 6.4f, 7.6f}, LIGHT = norm(-0.50f, 1.0f, 0.42f);
        private static final float[][] LJ = {norm(-0.50f, 1.0f, 0.42f), norm(-0.57f, 1.0f, 0.39f), norm(-0.45f, 1.0f, 0.48f), norm(-0.53f, 1.0f, 0.47f)};

        private static float[] norm(float x, float y, float z) {
            float l = len(x, y, z);
            return new float[]{x / l, y / l, z / l};
        }

        Scene() {
            int k = 0;
            float[][] rings = {{20, 0.285f}, {16, 0.215f}, {12, 0.145f}, {8, 0.08f}, {4, 0.025f}};
            float lx = -0.50f / len(0.50f, 0f, 0.42f), lz = 0.42f / len(0.50f, 0f, 0.42f);
            for (float[] ring : rings)
                for (int i = 0; i < (int) ring[0]; i++, k++) {
                    float r = ring[1];
                    sa[k] = (i + rn(k, 1) * 0.5f) / ring[0] * 6.2832f + r * 7f;
                    sr[k] = r;
                    slean[k] = r * 0.30f + (rn(k, 2) - 0.5f) * 0.03f;
                    stw[k] = (rn(k, 3) - 0.5f) * 0.5f;
                    sdy[k] = rn(k, 4) * 0.06f;
                    shh[k] = 0.86f + rn(k, 5) * 0.14f;
                    sdelay[k] = rn(k, 6) * 0.13f;
                    stint[k] = 0.92f + rn(k, 7) * 0.16f;
                    float facing = ((float) Math.cos(sa[k]) * lx + (float) Math.sin(sa[k]) * lz) * r / 0.285f;     // 朝光的那一側比較亮，背光那一側被前面的籤擋住
                    sshade[k] = 0.68f + 0.32f * sm((facing + 0.8f) / 1.6f);
                }
            sshade[PICK] = 1f;
            bake();
        }

        private static float rn(int k, int j) {
            float v = k * (0.618f + j * 0.271f) + j * 0.37f;
            return v - (float) Math.floor(v);
        }

        /** 換一間廟：回到稟報那一步。 */
        void reset(Temple tp) {
            temple = tp;
            phase = INTRO;
            t = 9f;
            holy = 0;
            lot = 0;
            ret = false;
            pickHas = false;
            jHas[0] = jHas[1] = false;
            jx[0] = -1.75f;
            jx[1] = -1.05f;
            jz[0] = jz[1] = 2.25f;
            jyaw[0] = 1.45f;
            jyaw[1] = 4.55f;
            jflat[0] = false;
            jflat[1] = true;
            if (tp != null && tp.tossOnly) {          // 純擲筊：籤筒收起來，筊杯擺在托盤中間
                jx[0] = -0.45f;
                jx[1] = 0.45f;
                jz[0] = jz[1] = 1.5f;
            }
            coin.rest();
            dirty = true;
            hiDone = false;
        }

        boolean ready() {
            return baked != null && epoch >= 0 && target[1].id != 0;
        }

        /** 籤是不是在筒裡（純擲筊的時候一直在筒裡）。 */
        private boolean stickIn(int p) {
            return p == INTRO || p == SHAKE || (temple != null && temple.tossOnly);
        }

        private void go(int p) {
            boolean inNew = stickIn(p), inOld = stickIn(phase);
            ret = inNew && !inOld;          // 籤原本在桌上、現在要回筒裡：先插回去再繼續
            System.arraycopy(pickM, 0, pickPrev, 0, 16);
            for (int i = 0; i < 2; i++) System.arraycopy(jM[i], 0, jPrev[i], 0, 16);
            phase = p;
            t = 0f;
            dirty = true;
            if (changed != null) changed.run();
        }

        private void draw1() {
            int n = temple.total();
            lot = temple.first + rnd.nextInt(n);
            holy = 0;
            final String text = temple.lotName(lot);
            final int seq = ++pickSeq;
            Thread th = new Thread(() -> {          // 這一支的籤號刻在籤上：另一條執行緒算，搖籤那幾秒內就好了
                ByteBuffer b = bakeStick(128, 1024, PICK + 1, text);
                if (seq == pickSeq) pickPending = b;
            }, "qiuqian-lot");
            th.setPriority(Thread.NORM_PRIORITY - 1);
            th.start();
            go(SHAKE);
        }

        private void newToss(boolean force) {
            forceHoly = force;
            launched = false;
            for (int i = 0; i < 2; i++) {
                bdone[i] = false;
                bx[i] = (temple.tossOnly ? 0f : 1.3f) + (i == 1 ? 0.4f : -0.4f);
                by[i] = 1.5f;
                bz[i] = 1.7f;
                byaw[i] = jyaw[i];
                bphi[i] = jflat[i] ? 3.14159f : 0f;
            }
            go(TOSS);
        }

        /** 鬆手：往上拋，各自帶著隨機的翻轉速度（結果就是這樣翻出來的，沒有預先決定）。 */
        private void launch() {
            launched = true;
            for (int i = 0; i < 2; i++) {
                float ex = 1.3f + (i == 1 ? 1f : -1f) * (0.42f + rnd.nextFloat() * 0.3f), ez = 0.3f + rnd.nextFloat() * 1.3f;
                if (temple.tossOnly) {              // 純擲筊：整個托盤都可以落
                    ex = (i == 1 ? 1f : -1f) * (0.45f + rnd.nextFloat() * 1.15f);
                    ez = -1.0f + rnd.nextFloat() * 2.5f;
                }
                bvy[i] = 5.4f + rnd.nextFloat() * 0.9f;
                bvx[i] = (ex - bx[i]) / 0.9f;
                bvz[i] = (ez - bz[i]) / 0.9f;
                bw[i] = (rnd.nextBoolean() ? 1f : -1f) * (13f + rnd.nextFloat() * 15f);
                bwyaw[i] = (rnd.nextFloat() - 0.5f) * 8f;
            }
        }

        /** 筊還沒躺平的時候再按確定：把還在空中、還在彈的那幾個往上撥。回傳有沒有撥到。 */
        private boolean flick() {
            if (!launched) return false;
            boolean any = false;
            for (int i = 0; i < 2; i++) {
                if (bdone[i]) continue;
                any = true;
                bvy[i] = Math.min(7.2f, Math.max(bvy[i], 0f) + 4.0f + rnd.nextFloat() * 2.2f);
                bw[i] += (rnd.nextBoolean() ? 1f : -1f) * (8f + rnd.nextFloat() * 10f);
                bvx[i] += (rnd.nextFloat() - 0.5f) * 2.2f;
                bvz[i] += (rnd.nextFloat() - 0.5f) * 2.2f;
                bwyaw[i] += (rnd.nextFloat() - 0.5f) * 7f;
            }
            return any;
        }

        /** 筊立著的時候中心離桌面多高（翻到側面時邊緣會先碰到桌子）。 */
        private static float edge(float phi) {
            return 0.17f * Math.abs((float) Math.sin(phi));
        }

        private void physics(float dt) {
            int n = Math.max(1, (int) Math.ceil(dt / 0.004f));
            float h = dt / n;
            for (int k = 0; k < n; k++)
                for (int i = 0; i < 2; i++) {
                    if (bdone[i]) {
                        bst[i] += h;
                        continue;
                    }
                    int o = 1 - i;
                    float dx = bx[i] - bx[o], dz = bz[i] - bz[o], d = (float) Math.sqrt(dx * dx + dz * dz);
                    if (d < 0.85f && d > 1e-4f && Math.abs(by[i] - by[o]) < 0.4f) {          // 兩個靠太近：互相推開，不會疊在一起
                        bvx[i] += dx / d * (0.85f - d) * 40f * h;
                        bvz[i] += dz / d * (0.85f - d) * 40f * h;
                    }
                    bvy[i] -= GRAV * h;
                    bx[i] += bvx[i] * h;
                    by[i] += bvy[i] * h;
                    bz[i] += bvz[i] * h;
                    bphi[i] += bw[i] * h;
                    byaw[i] += bwyaw[i] * h;
                    boolean wide = temple.tossOnly;          // 純擲筊沒有籤筒：整個托盤都是範圍
                    float xa = wide ? -2.0f : 0.75f, xb = wide ? 2.0f : 1.95f, za = wide ? -1.5f : -0.5f, zb = wide ? 2.2f : 2.1f;
                    if (bx[i] < xa && bvx[i] < 0f || bx[i] > xb && bvx[i] > 0f) bvx[i] = -bvx[i] * 0.5f;      // 不滾出托盤、不撞到籤和籤筒
                    if (bz[i] < za && bvz[i] < 0f || bz[i] > zb && bvz[i] > 0f) bvz[i] = -bvz[i] * 0.5f;
                    float lo = edge(bphi[i]);
                    if (by[i] <= lo && bvy[i] < 0f) {          // 碰到桌面：彈起來，速度和轉速都掉一截
                        by[i] = lo;
                        bvy[i] = -bvy[i] * 0.36f;
                        bvx[i] *= 0.5f;
                        bvz[i] *= 0.5f;
                        bw[i] *= 0.5f;
                        bwyaw[i] *= 0.5f;
                        if (bvy[i] < 1.3f) {                    // 彈不起來了：倒向比較近的那一面，晃幾下停住
                            bdone[i] = true;
                            bst[i] = 0f;
                            bphiS[i] = bphi[i];
                            int m = Math.round(bphi[i] / 3.14159f);
                            if (forceHoly && bdone[o] && (m & 1) == (Math.round(bphiT[o] / 3.14159f) & 1)) m += bphi[i] > m * 3.14159f ? 1 : -1;
                            bphiT[i] = m * 3.14159f;
                        }
                    }
                }
        }

        /** 確定鍵：往下一步。回傳 false＝現在正在動（搖籤、筊還沒落地），不收。 */
        boolean next() {
            if (temple == null) return false;
            if (temple.coin) {              // 拋硬幣：還在翻的時候再按是再彈一次
                if (phase == TOSS) return coin.flick();
                coin.launch();
                go(TOSS);
                return true;
            }
            if (temple.tossOnly) {          // 純擲筊：一直擲，不抽籤也不進籤詩
                if (phase == TOSS) return flick();
                newToss(false);
                return true;
            }
            if (phase == INTRO) draw1();
            else if (phase == DRAWN) newToss(false);
            else if (phase == TOSSED) {
                if (res != HOLY) draw1();
                else if (holy >= temple.need) go(DONE);
                else newToss(false);
            } else if (phase == DONE) return false;      // 籤詩那一步：確定鍵不動作，免得一按籤詩就不見；要再求一支按返回鍵
            else if (phase == TOSS) return flick();
            else return false;
            return true;
        }

        /** 籤詩看完，再求一支（回到稟報那一步）。 */
        void again() {
            holy = 0;
            go(INTRO);
        }

        /** 除錯：下一次擲筊一定是聖筊。 */
        boolean nextHoly() {
            if (temple != null && temple.coin) return next();
            if (temple != null && temple.tossOnly && phase != TOSS) {
                newToss(true);
                return true;
            }
            if (phase == DRAWN || (phase == TOSSED && res == HOLY && holy < temple.need)) {
                newToss(true);
                return true;
            }
            return next();
        }

        private float settle() {
            return phase == SHAKE || phase == TOSS ? 1e9f : phase == DRAWN ? 1.5f : phase == INTRO ? (ret ? RET + 0.2f : 0.8f) : 0f;
        }

        private static float drop(float tau, float h) {
            if (tau <= 0f) return h;
            float tf = (float) Math.sqrt(2f * h / GR);
            if (tau < tf) return h - 0.5f * GR * tau * tau;
            float b = h * 0.05f, vb = (float) Math.sqrt(2f * GR * b), t2 = tau - tf;
            return t2 < 2f * vb / GR ? vb * t2 - 0.5f * GR * t2 * t2 : 0f;
        }

        private void local(float[] o, int i, boolean shaking, float u, int cyc, float lift) {
            float off = 0f;
            if (shaking) {
                if (u < UP + HOLD) off = LH * shh[i] * lift;
                else {
                    float tau = u - UP - HOLD - sdelay[i];
                    if (i == PICK && cyc == NC - 1) off = tau <= 0f ? LH * shh[i] : STAY + (LH * shh[i] - STAY) * (float) Math.exp(-tau * 6f);      // 最後一次：這一支卡在上面沒滑回去
                    else off = drop(tau, LH * shh[i]);
                }
            }
            float g = 1f - 0.20f * lift, a = sa[i] + 0.32f * lift;
            System.arraycopy(tubeM, 0, o, 0, 16);
            trans(o, sr[i] * g * (float) Math.cos(a), 0.07f + sdy[i] + off, sr[i] * g * (float) Math.sin(a));
            rotY(o, 1.5708f - a + stw[i]);
            rotX(o, slean[i] * (1f - 0.6f * lift));
        }

        /** 算出這一刻每個東西的姿勢。 */
        private void pose() {
            float b = ease(t / 0.65f);
            float ts = Math.max(0f, t - (ret ? RET : 0f));          // 籤要先插回筒裡，搖籤等它回來才開始
            boolean shaking = phase == SHAKE;
            int cyc = shaking ? Math.min(NC - 1, (int) (ts / CYC)) : 0;
            float u = shaking ? ts - cyc * CYC : 0f;
            float hit = shaking ? u - UP - HOLD - 0.19f : -1f, rattle = hit > 0f ? 0.005f * (float) (Math.exp(-11f * hit) * Math.sin(46f * hit)) : 0f;
            idt(tubeM);
            trans(tubeM, -1.35f, 0f, 0.95f);
            rotZ(tubeM, rattle);
            rotX(tubeM, rattle * 0.6f);
            float lift = shaking && u < UP + HOLD ? sm(u / UP) : 0f;          // 手握著的時候：往上提，同時把籤攏在一起、轉一點
            for (int i = 0; i < NS; i++) local(sM[i], i, shaking, u, cyc, lift);

            // 抽到的那支：進出筒口都是直上直下——抽的時候先垂直拉出筒口、再移到桌上放平；放回去先移到筒口正上方、再垂直插回去
            float[] in = sM[PICK], table = tmp2;
            idt(table);
            trans(table, 0.05f, 0.03f, 2.45f);
            rotX(table, -1.5708f);
            float ext = 0f;
            boolean inTube = stickIn(phase);
            if (inTube) {
                if (ret && t < RET && pickHas) {
                    float k = t / RET;
                    if (k < 0.6f) {
                        float e = sm(k / 0.6f);
                        System.arraycopy(in, 0, tmp, 0, 16);
                        tmp[13] += RISE;
                        blend(pickM, pickPrev, tmp, e);
                        pickM[13] += (float) Math.sin(e * 3.1416f) * 0.35f;
                    } else {
                        System.arraycopy(in, 0, pickM, 0, 16);
                        pickM[13] += RISE * (1f - sm((k - 0.6f) / 0.4f));
                    }
                    ext = 1f - sm(k / 0.5f);
                } else System.arraycopy(in, 0, pickM, 0, 16);
            } else if (phase == DRAWN && pickHas) {
                float k = Math.min(1f, t / 1.35f);
                if (k < 0.4f) {
                    System.arraycopy(pickPrev, 0, pickM, 0, 16);
                    pickM[13] += RISE * sm(k / 0.4f);
                } else {
                    float e = sm((k - 0.4f) / 0.6f);
                    System.arraycopy(pickPrev, 0, tmp, 0, 16);
                    tmp[13] += RISE;
                    blend(pickM, tmp, table, e);
                    pickM[13] += (float) Math.sin(e * 3.1416f) * 0.35f;
                }
                ext = sm((k - 0.4f) / 0.6f);
            } else {
                System.arraycopy(table, 0, pickM, 0, 16);
                ext = 1f;
            }
            pickExt = ext;
            pickHas = true;

            // 筊杯：平常躺在左前方；擲的時候先拿起來，再拋、翻、落地彈兩下
            for (int i = 0; i < 2; i++) {
                float[] m = tmp;
                idt(m);
                if (phase == TOSS && launched) {
                    float y = by[i], phi = bphi[i];
                    if (bdone[i]) {                 // 倒下去以後晃幾下：平面朝上＝圓的那面著地，晃得久一點
                        float tau = bst[i], k = (float) (Math.exp(-9f * tau) * Math.cos(11f * tau));
                        boolean flatUp = (Math.round(bphiT[i] / 3.14159f) & 1) == 1;
                        phi = bphiT[i] + (bphiS[i] - bphiT[i]) * k + (flatUp ? 0.22f : 0.04f) * (float) (Math.exp(-3.2f * tau) * Math.sin(13f * tau));
                        y = edge(phi);
                    }
                    trans(m, bx[i], (float) JH / 2f * JS + y, bz[i]);
                    rotY(m, byaw[i]);
                    rotX(m, phi);
                    scale(m, JS);
                    System.arraycopy(m, 0, jM[i], 0, 16);
                    jHas[i] = true;
                    continue;
                } else if (phase == TOSS) {         // 還拿在手上：從桌上拿起來
                    trans(m, bx[i], (float) JH / 2f * JS + by[i], bz[i]);
                    rotY(m, byaw[i]);
                    rotX(m, bphi[i]);
                } else {
                    trans(m, jx[i], (float) JH / 2f * JS, jz[i]);
                    rotY(m, jyaw[i]);
                    rotX(m, jflat[i] ? 3.14159f : 0f);
                }
                scale(m, JS);
                blend(jM[i], jHas[i] ? jPrev[i] : null, m, phase == TOSS ? sm(t / LIFT) : b);
                jHas[i] = true;
            }
        }

        // ---- GL

        private int mesh(int slot, float[] data) {
            int[] id = new int[1];
            GLES20.glGenBuffers(1, id, 0);
            FloatBuffer fb = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(data).position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id[0]);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.length * 4, fb, GLES20.GL_STATIC_DRAW);
            vbo[slot] = id[0];
            vn[slot] = data.length / VS;
            return id[0];
        }

        private void texture(int slot, ByteBuffer px, int w, int h, boolean mip, boolean repeatS) {
            if (texId[slot] == 0) {
                int[] id = new int[1];
                GLES20.glGenTextures(1, id, 0);
                texId[slot] = id[0];
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[slot]);
            px.position(0);
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, mip ? GLES20.GL_LINEAR_MIPMAP_LINEAR : GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, repeatS ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            if (mip) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        }

        private boolean setup(GlassRenderer r, int w, int h) {
            Baked bk = baked;
            if (bk == null) return false;
            if (epoch != r.epoch) {                 // 第一次，或 GL 環境重建過：全部重來
                epoch = r.epoch;
                prog = r.program(VSRC, FSRC, "aPos", "aNor", "aUV", "aCol", "aAo", "aSh");
                flat = r.program(VFLAT, FFLAT, "aPos", "aG");
                trayP = r.program(VTRAY, FTRAY, "aPos", "aG");
                blurP = r.program(VBLUR, FBLUR, "aPos");
                int[] qid = new int[1];
                GLES20.glGenBuffers(1, qid, 0);
                vbo[10] = qid[0];
                FloatBuffer qb = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();
                qb.put(new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}).position(0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[10]);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 48, qb, GLES20.GL_STATIC_DRAW);
                sFbo[0] = sFbo[1] = 0;
                uTintL = prog.u("uTint");
                uShadeL = prog.u("uShade");
                uUVL = prog.u("uUV");
                mesh(0, bk.stickHi);
                mesh(1, bk.stickMid);
                mesh(2, bk.stickLo);
                mesh(3, bk.jiao);
                mesh(4, bk.tube);
                mesh(5, bk.floor);
                mesh(8, bk.jiaoLo);
                mesh(9, bk.tubeLo);
                mesh(11, bk.coin);
                mesh(12, bk.coinLo);
                coinP = r.program(Coin.VS, Coin.FS, "aPos", "aNor", "aUV");
                int[] id2 = new int[2];
                GLES20.glGenBuffers(2, id2, 0);
                vbo[6] = id2[0];
                vbo[7] = id2[1];
                batchC = new float[(NS - 1) * bk.stickMid.length];
                batchS = new float[(NS - 1) * bk.stickLo.length / VS * 4];
                batchCB = ByteBuffer.allocateDirect(batchC.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                batchSB = ByteBuffer.allocateDirect(batchS.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                vn[6] = batchC.length / VS;
                vn[7] = batchS.length / 4;
                batchStale = true;
                orderOk = false;
                java.util.Arrays.fill(texId, 0);
                texture(0, bk.stickTex, 64, 512, true, false);
                texture(2, bk.jiaoTex, 512, 512, false, false);
                texture(3, bk.tubeTex, 256, 128, false, true);
                texture(4, bk.coinTex, COIN_N * 2, COIN_N, true, false);
                pickReady = false;
                fbo[0] = fbo[1] = 0;
                target[0].id = target[1].id = 0;
                dirty = true;
            }
            if (fbo[1] == 0 || bw0 != w || bh0 != h) {
                bw0 = w;
                bh0 = h;
                for (int k = 1; k < 2; k++) {          // 只用到兩倍大的那一張（停著的畫面）；動的東西直接畫到螢幕上
                    int[] id = new int[1];
                    if (fbo[k] != 0) {
                        GLES20.glDeleteFramebuffers(1, new int[]{fbo[k]}, 0);
                        GLES20.glDeleteRenderbuffers(1, new int[]{rbo[k]}, 0);
                        GLES20.glDeleteTextures(1, new int[]{target[k].id}, 0);
                    }
                    int tw = w * (k + 1), th = h * (k + 1);
                    GlassRenderer.Tex tg = target[k];
                    GLES20.glGenTextures(1, id, 0);
                    tg.id = id[0];
                    tg.w = tw;
                    tg.h = th;
                    tg.epoch = r.epoch;
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tg.id);
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glGenRenderbuffers(1, id, 0);
                    rbo[k] = id[0];
                    GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, rbo[k]);
                    GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, tw, th);
                    GLES20.glGenFramebuffers(1, id, 0);
                    fbo[k] = id[0];
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[k]);
                    GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tg.id, 0);
                    GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, rbo[k]);
                }
                sw = Math.max(8, w / SDIV);
                sh = Math.max(8, h / SDIV);
                for (int k = 0; k < 2; k++) {
                    int[] id = new int[1];
                    if (sFbo[k] != 0) {
                        GLES20.glDeleteFramebuffers(1, new int[]{sFbo[k]}, 0);
                        GLES20.glDeleteTextures(1, new int[]{sTex[k]}, 0);
                    }
                    GLES20.glGenTextures(1, id, 0);
                    sTex[k] = id[0];
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sTex[k]);
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, sw, sh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glGenFramebuffers(1, id, 0);
                    sFbo[k] = id[0];
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFbo[k]);
                    GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, sTex[k], 0);
                }
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                // 鏡頭：斜上方往下看。投影上下顛倒著畫：離屏貼圖的第一列是最下面，貼到畫面上時剛好正過來
                float f = 1f / (float) Math.tan(0.62f / 2f), asp = w / (float) h, n = 3f, fa = 24f;
                java.util.Arrays.fill(proj, 0f);
                proj[0] = f / asp;
                proj[5] = -f;
                proj[10] = (fa + n) / (n - fa);
                proj[11] = -1f;
                proj[14] = 2f * fa * n / (n - fa);
                float[] c = {0f, 0.7f, 0.55f};
                float fx = c[0] - EYE[0], fy = c[1] - EYE[1], fz = c[2] - EYE[2], fl = len(fx, fy, fz);
                fx /= fl;
                fy /= fl;
                fz /= fl;
                float sx = fy * 0f - fz * 1f, sy = fz * 0f - fx * 0f, sz = fx * 1f - fy * 0f, sl = len(sx, sy, sz);
                sx /= sl;
                sy /= sl;
                sz /= sl;
                float ux = sy * fz - sz * fy, uy = sz * fx - sx * fz, uz = sx * fy - sy * fx;
                float[] v = view;
                v[0] = sx;
                v[1] = ux;
                v[2] = -fx;
                v[3] = 0f;
                v[4] = sy;
                v[5] = uy;
                v[6] = -fy;
                v[7] = 0f;
                v[8] = sz;
                v[9] = uz;
                v[10] = -fz;
                v[11] = 0f;
                v[12] = -(sx * EYE[0] + sy * EYE[1] + sz * EYE[2]);
                v[13] = -(ux * EYE[0] + uy * EYE[1] + uz * EYE[2]);
                v[14] = fx * EYE[0] + fy * EYE[1] + fz * EYE[2];
                v[15] = 1f;
                mul(vp, proj, view);
                proj[5] = -proj[5];
                mul(vpS, proj, view);          // 直接畫到螢幕用的：不用上下顛倒
                proj[5] = -proj[5];
                dirty = true;
                hiDone = false;
                hiEver = false;
            }
            ByteBuffer pp = pickPending;
            if (pp != null) {
                pickPending = null;
                texture(1, pp, 128, 1024, true, false);
                pickReady = true;
                dirty = true;
            }
            return true;
        }

        private static final float[] IDENT = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

        /** 把筒裡每一支籤的頂點乘上它現在的姿勢，合成兩批（畫物件用的、畫影子用的）送進 GPU。 */
        private void batch() {
            Baked bk = baked;
            // 搖的那幾秒每格都在動：畫物件那一批不重算（兩萬多個頂點每格重算重傳太慢），改成一支一支各帶自己的姿勢去畫，
            // 模型跟停著時同一個（有厚度；換成簡化的，籤的邊緣看起來是破的），前後順序沿用上一次排好的。
            // 每格重算的只剩影子那一批（最簡單的模型、只有位置）
            float[] lo = bk.stickLo, mid = bk.stickMid;
            boolean fast = phase == SHAKE && orderOk;
            orderOk = true;
            int oc = 0, os = 0;
            if (!fast) for (int i = 0; i < NS; i++) {
                order[i] = i;
                float dx = sM[i][12] - EYE[0], dz = sM[i][14] - EYE[2];
                odist[i] = dx * dx + dz * dz;
            }
            if (!fast) for (int a = 1; a < NS; a++) {          // 由近到遠：近的先畫，後面被擋住的像素不用算光（這顆 GPU 慢在算像素）
                int v = order[a];
                int b = a - 1;
                while (b >= 0 && odist[order[b]] > odist[v]) {
                    order[b + 1] = order[b];
                    b--;
                }
                order[b + 1] = v;
            }
            for (int q = 0; q < NS; q++) {
                int i = order[q];
                if (i == PICK) continue;
                float[] m = sM[i];
                float tint = stint[i], sh = sshade[i];
                if (!fast) for (int v = 0; v < mid.length; v += VS) {
                    float x = mid[v], y = mid[v + 1], z = mid[v + 2], nx = mid[v + 3], ny = mid[v + 4], nz = mid[v + 5];
                    batchC[oc] = m[0] * x + m[4] * y + m[8] * z + m[12];
                    batchC[oc + 1] = m[1] * x + m[5] * y + m[9] * z + m[13];
                    batchC[oc + 2] = m[2] * x + m[6] * y + m[10] * z + m[14];
                    batchC[oc + 3] = m[0] * nx + m[4] * ny + m[8] * nz;
                    batchC[oc + 4] = m[1] * nx + m[5] * ny + m[9] * nz;
                    batchC[oc + 5] = m[2] * nx + m[6] * ny + m[10] * nz;
                    batchC[oc + 6] = mid[v + 6];
                    batchC[oc + 7] = mid[v + 7];
                    batchC[oc + 8] = mid[v + 8] * tint;
                    batchC[oc + 9] = mid[v + 9] * tint;
                    batchC[oc + 10] = mid[v + 10] * tint;
                    batchC[oc + 11] = mid[v + 11];
                    batchC[oc + 12] = sh;
                    oc += VS;
                }
                for (int v = 0; v < lo.length; v += VS) {
                    if (lo[v + 5] < -0.5f) continue;          // 影子只要一面：背面壓平以後跟正面是同一塊
                    float x = lo[v], y = lo[v + 1], z = lo[v + 2];
                    batchS[os] = m[0] * x + m[4] * y + m[8] * z + m[12];
                    batchS[os + 1] = m[1] * x + m[5] * y + m[9] * z + m[13];
                    batchS[os + 2] = m[2] * x + m[6] * y + m[10] * z + m[14];
                    batchS[os + 3] = 0f;
                    os += 4;
                }
            }
            if (!fast) {
                batchCB.position(0);
                batchCB.put(batchC, 0, oc).position(0);
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[6]);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, oc * 4, batchCB, GLES20.GL_DYNAMIC_DRAW);
                vn[6] = oc / VS;
            }
            batchSB.position(0);
            batchSB.put(batchS, 0, os).position(0);
            vn[7] = os / 4;
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[7]);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, os * 4, batchSB, GLES20.GL_DYNAMIC_DRAW);
        }

        private void bind(int slot, boolean full) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[slot]);
            GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, VS * 4, 0);
            if (!full) {
                GLES20.glVertexAttribPointer(1, 1, GLES20.GL_FLOAT, false, VS * 4, 44);       // 托盤的亮度
                return;
            }
            GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, VS * 4, 12);
            GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, VS * 4, 24);
            GLES20.glVertexAttribPointer(3, 3, GLES20.GL_FLOAT, false, VS * 4, 32);
            GLES20.glVertexAttribPointer(4, 1, GLES20.GL_FLOAT, false, VS * 4, 44);
            GLES20.glVertexAttribPointer(5, 1, GLES20.GL_FLOAT, false, VS * 4, 48);
        }

        /** 把所有東西畫一遍；[p] 是物件用的程式，或影子用的（只送位置，籤用最簡單的模型）。 */
        private void objects(GlassRenderer.Prog p, int what) {
            boolean full = p == prog;
            int uM = p.u("uM"), uExt = p.u("uExt");
            GLES20.glUniform3f(uExt, 0f, 0f, 1f);
            if (what != JIAO_ONLY && !temple.tossOnly) others(p, full, uM, uExt);      // 純擲筊：籤筒和籤都收起來
            if (what == NO_JIAO) return;
            if (temple.coin) {              // 拋硬幣：影子在這裡畫，金幣本身用自己的著色器（見 render）
                if (!full) {
                    coin.matrix(coinM, 0f, COIN_Z);
                    bind(12, false);
                    GLES20.glUniformMatrix4fv(uM, 1, false, coinM, 0);
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[12]);
                }
                return;
            }
            // 筊杯
            if (full) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[2]);
                GLES20.glUniform3f(uTintL, 1f, 1f, 1f);
                GLES20.glUniform2f(uShadeL, 1f, -10f);
            }
            bind(full ? 3 : 8, full);
            for (int i = 0; i < 2; i++) {
                if (full) GLES20.glUniform4f(uUVL, 1f, 0.5f, 0f, i * 0.5f);
                GLES20.glUniformMatrix4fv(uM, 1, false, jM[i], 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[full ? 3 : 8]);
            }
        }

        private void others(GlassRenderer.Prog p, boolean full, int uM, int uExt) {
            // 籤筒
            if (full) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[3]);
                GLES20.glUniform4f(uUVL, 1f, 1f, 0f, 0f);
                GLES20.glUniform3f(uTintL, 1f, 1f, 1f);
                GLES20.glUniform2f(uShadeL, 1f, -10f);
            }
            bind(full ? 4 : 9, full);
            GLES20.glUniformMatrix4fv(uM, 1, false, tubeM, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[full ? 4 : 9]);
            // 筒裡的籤
            if (full) GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[0]);
            if (full && phase == SHAKE && orderOk) {          // 搖籤：一支一支畫（見 batch）
                bind(1, true);
                for (int q = 0; q < NS; q++) {
                    int i = order[q];
                    if (i == PICK) continue;
                    GLES20.glUniform3f(uTintL, stint[i], stint[i], stint[i]);
                    GLES20.glUniform2f(uShadeL, sshade[i], TH2);
                    GLES20.glUniformMatrix4fv(uM, 1, false, sM[i], 0);
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[1]);
                }
                GLES20.glUniform3f(uTintL, 1f, 1f, 1f);
            } else {
                if (full) {
                    GLES20.glUniform2f(uShadeL, 1f, TH2);
                    bind(6, true);
                } else {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[7]);
                GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 16, 0);
                GLES20.glVertexAttribPointer(1, 1, GLES20.GL_FLOAT, false, 16, 12);
            }
                GLES20.glUniformMatrix4fv(uM, 1, false, IDENT, 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[full ? 6 : 7]);
            }
            // 抽到的那支
            boolean inside = stickIn(phase);
            if (full) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[pickReady ? 1 : 0]);
                GLES20.glUniform3f(uTintL, 1f, 1f, 1f);
                GLES20.glUniform2f(uShadeL, 1f, inside && !(ret && t < RET) ? TH2 : -10f);
            }
            int pm = full ? 0 : 2;
            bind(pm, full);
            GLES20.glUniform3f(uExt, SEXT * pickExt, T1, H0);
            GLES20.glUniformMatrix4fv(uM, 1, false, pickM, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[pm]);
            GLES20.glUniform3f(uExt, 0f, 0f, 1f);
        }

        /**
         * 繪圖執行緒，每格（在主畫面開始畫之前）：往前走 [dt] 秒，有東西在動就把場景重畫到離屏貼圖。
         * [w]、[h]＝場景在畫面上的大小（像素）。
         */
        void update(GlassRenderer r, float dt, int w, int h) {
            if (temple == null) return;
            t += dt;
            if (phase == SHAKE && t > SHAKE_T + (ret ? RET : 0f)) go(DRAWN);
            else if (phase == TOSSED && !temple.tossOnly && res == HOLY && holy >= temple.need && t > 1.6f) go(DONE);      // 聖筊湊齊：停一下讓人看清楚，自己進籤詩
            else if (phase == TOSS && temple.coin) {
                coin.step(Math.min(dt, 0.05f));
                if (coin.settled()) {
                    res = coin.up() ? HOLY : YIN;          // 借用擲筊的結果欄：正面／反面
                    go(TOSSED);
                }
            } else if (phase == TOSS) {
                if (!launched && t >= LIFT) launch();
                if (launched) physics(Math.min(dt, 0.05f));
                if (bdone[0] && bdone[1] && bst[0] > 0.9f && bst[1] > 0.9f) {          // 兩個都躺平了：看結果
                    boolean a = false, b = false;
                    for (int i = 0; i < 2; i++) {
                        jx[i] = bx[i];
                        jz[i] = bz[i];
                        jyaw[i] = byaw[i];
                        jflat[i] = (Math.round(bphiT[i] / 3.14159f) & 1) == 1;
                        if (i == 0) a = jflat[i];
                        else b = jflat[i];
                    }
                    res = a != b ? HOLY : a ? LAUGH : YIN;
                    if (res == HOLY) holy++;
                    else if (temple.tossOnly) holy = 0;          // 純擲筊：算連續幾個聖筊
                    go(TOSSED);
                }
            }
            if (!setup(r, w, h)) return;
            boolean moving = t < settle();
            if (phase != TOSS) bgDone = false;
            if (moving) hiDone = false;
            else if (hiDone && !dirty) return;          // 沒有東西在動、精細的那一張也畫好了：不重畫
            dirty = false;
            hiDone = !moving;
            pose();
            if (batchStale || phase == SHAKE) {
                batch();
                batchStale = phase == SHAKE;          // 搖完以後還要再合一次（最後的定位）
            }
            // 影子：每次重畫都先把所有東西的影子畫到一張小貼圖上、做高斯模糊；托盤畫的時候把它墊在底下。
            // 停著、搖籤、擲筊走的是同一條路，所以影子動的時候和停下來以後是同一個樣子。
            shadow();
            // 停著：整個場景在兩倍大的離屏貼圖上畫一次（邊緣平滑），之後每格只是貼上去。
            // 動的時候不經過那張大貼圖，直接畫到螢幕上（這顆 GPU 多一趟大的離屏、多貼一張大圖就掉十幾格）：
            // 搖籤整個場景都直接畫；擲筊會動的只有兩個筊，其他物件先在離屏貼圖上畫一次，每格依序是
            // 托盤與影子（直接畫）、那張物件貼圖、兩個筊（直接畫；筊在桌子靠觀眾這一側、又在空中，本來就擋在其他東西前面）。
            if (!moving) {
                fbo(ALL, true);
                direct = -1;
            } else if (phase == TOSS) {
                if (!bgDone) {
                    fbo(NO_JIAO, false);
                    bgDone = true;
                }
                direct = JIAO_ONLY;
            } else {
                if (!hiEver) fbo(ALL, true);          // 還沒有任何一張停著的畫面（剛開頁、正在淡入）：先畫一張墊著
                direct = ALL;
            }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, r.W, r.H);
        }

        private static final int ALL = 0, NO_JIAO = 1, JIAO_ONLY = 2, TRAY_ONLY = 3;
        private static final float SHADOW = 0.50f;          // 影子最深的地方擋掉多少光
        private boolean bgDone;
        private int direct = -1;          // 這一格有哪些東西要直接畫到螢幕上：-1＝沒有
        private final float[] vpS = new float[16];

        /** 影子貼圖：每個東西沿著光的方向壓平到桌面上，畫成一片「有擋到」，再模糊一次。 */
        private void shadow() {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFbo[0]);
            GLES20.glViewport(0, 0, sw, sh);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glClearColor(0f, 0f, 0f, 0f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glEnableVertexAttribArray(0);
            GLES20.glEnableVertexAttribArray(1);
            for (int i = 2; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
            GLES20.glUseProgram(flat.id);
            GLES20.glUniformMatrix4fv(flat.u("uVP"), 1, false, vpS, 0);
            GLES20.glUniform3f(flat.u("uL"), LJ[0][0], LJ[0][1], LJ[0][2]);
            objects(flat, ALL);

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFbo[1]);
            GLES20.glUseProgram(blurP.id);
            GLES20.glDisableVertexAttribArray(1);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[10]);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sTex[0]);
            GLES20.glUniform1i(blurP.u("uS"), 0);
            GLES20.glUniform2f(blurP.u("uT"), 1.5f / sw, 1.5f / sh);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6);
        }

        private void fbo(int what, boolean tray) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[1]);
            GLES20.glViewport(0, 0, target[1].w, target[1].h);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glDepthMask(true);
            GLES20.glClearColor(0f, 0f, 0f, 0f);
            GLES20.glClearDepthf(1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            if (tray) tray(vp);
            render(what, vp);
            hiEver = true;
        }

        /** 直接畫到螢幕上的那一塊（左上角 [x],[y]、大小 [w]×[h]，像素）。借用螢幕的深度緩衝，用完清回去。 */
        private void screen(GlassRenderer r, int x, int y, int w, int h, int what) {
            GLES20.glViewport(x, r.H - y - h, w, h);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(x, r.H - y - h, w, h);
            if (what == ALL || what == TRAY_ONLY) tray(vpS);
            if (what != TRAY_ONLY) {
                GLES20.glDepthMask(true);
                GLES20.glClearDepthf(1f);
                GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
                render(what, vpS);
                GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
            }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glViewport(0, 0, r.W, r.H);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            r.unbind();
        }

        /** 玻璃托盤，連同墊在底下的影子。 */
        private void tray(float[] vp) {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glEnableVertexAttribArray(0);
            GLES20.glEnableVertexAttribArray(1);
            for (int i = 2; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
            GLES20.glUseProgram(trayP.id);
            GLES20.glUniformMatrix4fv(trayP.u("uVP"), 1, false, vp, 0);
            GLES20.glUniformMatrix4fv(trayP.u("uSVP"), 1, false, vpS, 0);
            GLES20.glUniform1i(trayP.u("uS"), 0);
            GLES20.glUniform1f(trayP.u("uA"), SHADOW);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sTex[1]);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            bind(5, false);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[5]);
        }

        private void render(int what, float[] vp) {
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glDepthFunc(GLES20.GL_LESS);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUseProgram(prog.id);
            for (int i = 0; i < 6; i++) GLES20.glEnableVertexAttribArray(i);
            GLES20.glUniformMatrix4fv(prog.u("uVP"), 1, false, vp, 0);
            GLES20.glUniform3f(prog.u("uEye"), EYE[0], EYE[1], EYE[2]);
            GLES20.glUniform3f(prog.u("uLight"), LIGHT[0], LIGHT[1], LIGHT[2]);
            GLES20.glUniform1i(prog.u("uTex"), 0);
            objects(prog, what);
            if (temple.coin && what != NO_JIAO) {
                GLES20.glUseProgram(coinP.id);
                GLES20.glUniformMatrix4fv(coinP.u("uVP"), 1, false, vp, 0);
                GLES20.glUniform3f(coinP.u("uEye"), EYE[0], EYE[1], EYE[2]);
                GLES20.glUniform3f(coinP.u("uLight"), LIGHT[0], LIGHT[1], LIGHT[2]);
                GLES20.glUniform1i(coinP.u("uTex"), 0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId[4]);
                coin.matrix(coinM, 0f, COIN_Z);
                bind(11, true);
                GLES20.glUniformMatrix4fv(coinP.u("uM"), 1, false, coinM, 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vn[11]);
            }
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            for (int i = 1; i < 6; i++) GLES20.glDisableVertexAttribArray(i);
        }

        /** 繪圖執行緒（ui.draw 裡）：把場景放到畫面上，位置和大小是像素。停著的部分是貼圖，動的部分當場畫。 */
        void draw(GlassRenderer r, float x, float y, float w, float h, float a) {
            if (temple == null || !ready() || target[1].epoch != r.epoch) return;
            if (direct < 0 || a <= 0.99f) {          // 停著；或整頁正在淡入淡出：只貼上一張畫好的
                r.sprite(target[1], x, y, w, h, a);
                return;
            }
            int X = Math.round(x) + r.OX, Y = Math.round(y) + r.OY, W = Math.round(w), H = Math.round(h);
            if (direct == JIAO_ONLY) {
                screen(r, X, Y, W, H, TRAY_ONLY);
                r.sprite(target[1], x, y, w, h, a);
            }
            screen(r, X, Y, W, H, direct);
        }
    }
}
