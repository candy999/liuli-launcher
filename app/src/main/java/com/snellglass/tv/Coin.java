package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 拋硬幣：物理、模型、表面貼圖、金屬的著色器。移植自作者另一個專案的拋金幣（coin.ts、coin-toss.ts），
 * 兩面的圖案換成琉璃自己的：正面「正」字、反面「反」字。
 *
 * 結果是真的翻出來的：給隨機的速度與轉速，躺平後看哪一面朝上，沒有預先決定。
 * 畫面由求籤的場景（{@link Qiuqian.Scene}）負責，這裡不碰 GL。
 */
final class Coin {
    /** 半徑、一半的厚度。 */
    static final float CR = 0.67f, CT = 0.042f;
    private static final double G = 21, BOUNCE = 0.42, GRIP = 0.32, RANGE = 0.75, IA = 0.5 * CR * CR, IT = 0.25 * CR * CR + CT * CT / 3.0;      // 繞軸心轉、翻面的慣性

    private Coin() {
    }

    // ------------------------------------------------------------------ 物理

    /** 一片有厚度的圓盤：邊緣碰到桌面會彈、會因摩擦滾起來，最後貼著桌面轉幾圈才躺平。質量當作 1。 */
    static final class Body {
        private final java.util.Random rnd = new java.security.SecureRandom();
        private final double[] p = {0, CT, 0}, v = {0, 0, 0}, L = {0, 0, 0};
        private double[] q = {0, 0, 0, 1};
        private boolean done = true;
        private double t, still;

        private static double[] cross(double[] a, double[] b) {
            return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
        }

        private static double dot(double[] a, double[] b) {
            return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
        }

        /** 正面朝哪個方向。 */
        private double[] axis() {
            double x = q[0], y = q[1], z = q[2], w = q[3];
            return new double[]{2 * (x * y - w * z), 1 - 2 * (x * x + z * z), 2 * (y * z + w * x)};
        }

        /** 角動量 → 轉速。 */
        private static double[] spin(double[] a, double[] l) {
            double k = dot(a, l) * (1 / IA - 1 / IT);
            return new double[]{l[0] / IT + a[0] * k, l[1] / IT + a[1] * k, l[2] / IT + a[2] * k};
        }

        /** 從旁邊往上彈：主要是翻面，帶一點自轉。 */
        private void kick(double up, double turn) {
            double a = rnd.nextDouble() * 2 * Math.PI, s = IT * turn, twist = IA * (rnd.nextDouble() - 0.5) * 9;
            double[] ax = axis();
            v[0] = v[0] * 0.4 + (rnd.nextDouble() - 0.5) * 1.5 - p[0] * 0.9;
            v[1] = up;
            v[2] = v[2] * 0.4 + (rnd.nextDouble() - 0.5) * 1.5 - p[2] * 0.9;
            L[0] = Math.cos(a) * s + ax[0] * twist;
            L[1] = ax[1] * twist;
            L[2] = Math.sin(a) * s + ax[2] * twist;
        }

        private static double ease(double[] a, double[] r, double[] n) {
            return 1 + dot(n, cross(spin(a, cross(r, n)), r));
        }

        /** 邊緣某一點碰到桌面：往上彈，加上摩擦。 */
        private void hit(double[] a, double[] r) {
            double[] c = cross(spin(a, L), r);
            double vx = v[0] + c[0], vy = v[1] + c[1], vz = v[2] + c[2];
            if (vy >= 0) return;
            double jn = -(1 + (vy < -0.7 ? BOUNCE : 0)) * vy / ease(a, r, new double[]{0, 1, 0}), slip = Math.hypot(vx, vz);
            double[] j = {0, jn, 0};
            if (slip > 1e-5) {
                double[] d = {-vx / slip, 0, -vz / slip};
                double jt = Math.min(GRIP * jn, slip / ease(a, r, d));
                j[0] = d[0] * jt;
                j[2] = d[2] * jt;
            }
            double[] m = cross(r, j);
            for (int i = 0; i < 3; i++) {
                v[i] += j[i];
                L[i] += m[i];
            }
        }

        private void sub(double h) {
            t += h;
            v[1] -= G * h;
            double out = Math.hypot(p[0], p[2]) - RANGE;
            if (out > 0) {          // 滾太遠會慢慢彎回來
                double k = (95 * out + 400 * Math.max(0, out - 0.5)) * h / (out + RANGE);
                v[0] -= p[0] * k;
                v[2] -= p[2] * k;
            }
            double[] a = axis(), w = spin(a, L);
            for (int i = 0; i < 3; i++) p[i] += v[i] * h;
            double x = q[0], y = q[1], z = q[2], s = q[3];
            q = new double[]{x + h / 2 * (w[0] * s + w[1] * z - w[2] * y), y + h / 2 * (w[1] * s + w[2] * x - w[0] * z), z + h / 2 * (w[2] * s + w[0] * y - w[1] * x), s - h / 2 * (w[0] * x + w[1] * y + w[2] * z)};
            double n = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            for (int i = 0; i < 4; i++) q[i] /= n;
            // 兩面各看四點：最低的那一點，和它的左右與對面（平躺時由四點撐住）
            double[] b = axis(), d = {b[0] * b[1], b[1] * b[1] - 1, b[2] * b[1]};
            double l = Math.sqrt(dot(d, d));
            if (l < 1e-4) {
                d = new double[]{1, 0, 0};
                l = 1;
            }
            for (int i = 0; i < 3; i++) d[i] /= l;
            double[] e = cross(b, d);
            double deep = 0;
            boolean touch = false;
            int[][] pts = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int face = 1; face >= -1; face -= 2)
                for (int[] pt : pts) {
                    double[] r = new double[3];
                    for (int m = 0; m < 3; m++) r[m] = b[m] * CT * face + (d[m] * pt[0] + e[m] * pt[1]) * CR;
                    double y0 = p[1] + r[1];
                    if (y0 < 0.001) {
                        deep = Math.min(deep, y0);
                        touch = true;
                        hit(b, r);
                    }
                }
            p[1] -= deep * 0.3;
            if (touch) {          // 桌面吃掉的力：越平躺、拖得越久，停得越快
                double flat = Math.abs(b[1]), k = Math.exp(-h * (0.5 + 1.6 * flat * flat + Math.max(0, t - 1.6) * 3 * flat));
                for (int i = 0; i < 3; i++) L[i] *= k;
                if (flat < 0.14 + Math.max(0, t - 2.6) * 0.4) {          // 剛好立在邊上：輕輕讓它往比較斜的那邊倒
                    double lean = (b[1] < 0 ? -1 : 1) * (2.2 + Math.max(0, t - 2.6) * 16) * h;
                    L[0] -= b[2] * lean;
                    L[2] += b[0] * lean;
                }
                double roll = Math.exp(-h * (0.4 + Math.max(0, t - 1.6) * 2));
                v[0] *= roll;
                v[2] *= roll;
                still = flat > 0.9985 && Math.sqrt(dot(v, v)) < 0.25 ? still + h : 0;
                if (still > 0.06) {
                    done = true;
                    settle(b[1] > 0);
                }
            } else still = 0;
        }

        /** 躺平：留住目前的方向，只把最後一點點傾斜去掉。 */
        private void settle(boolean up) {
            q = up ? new double[]{0, q[1], 0, q[3]} : new double[]{q[0], 0, q[2], 0};
            double n = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            for (int i = 0; i < 4; i++) q[i] /= n;
            p[1] = CT;
            v[0] = v[1] = v[2] = L[0] = L[1] = L[2] = 0;
        }

        /** 放回托盤中間、正面朝上。 */
        void rest() {
            p[0] = p[2] = 0;
            p[1] = CT;
            v[0] = v[1] = v[2] = L[0] = L[1] = L[2] = 0;
            q = new double[]{0, 0, 0, 1};
            done = true;
        }

        void launch() {
            done = false;
            t = still = 0;
            kick(6.4 + rnd.nextDouble() * 1.2, 27 + rnd.nextDouble() * 14);
        }

        /** 還沒停下來時再按一下：再往上彈一次。 */
        boolean flick() {
            if (done) return false;
            t = Math.min(t, 0.4);
            still = 0;
            kick(Math.max(v[1], 0) + 4.4 + rnd.nextDouble() * 1.4, 25 + rnd.nextDouble() * 16);          // 高度不設上限：連按會越彈越高
            return true;
        }

        void step(double dt) {
            int n = (int) Math.ceil(dt * 1000);
            for (int i = 0; i < n && !done; i++) sub(dt / n);
        }

        boolean settled() {
            return done;
        }

        /** 正面朝上。 */
        boolean up() {
            return axis()[1] > 0;
        }

        /** 目前的姿勢（欄優先的 4×4），整個往 (ox, oz) 平移。 */
        void matrix(float[] o, float ox, float oz) {
            double x = q[0], y = q[1], z = q[2], w = q[3];
            o[0] = (float) (1 - 2 * (y * y + z * z));
            o[1] = (float) (2 * (x * y + w * z));
            o[2] = (float) (2 * (x * z - w * y));
            o[3] = 0f;
            o[4] = (float) (2 * (x * y - w * z));
            o[5] = (float) (1 - 2 * (x * x + z * z));
            o[6] = (float) (2 * (y * z + w * x));
            o[7] = 0f;
            o[8] = (float) (2 * (x * z + w * y));
            o[9] = (float) (2 * (y * z - w * x));
            o[10] = (float) (1 - 2 * (x * x + y * y));
            o[11] = 0f;
            o[12] = (float) p[0] + ox;
            o[13] = (float) p[1];
            o[14] = (float) p[2] + oz;
            o[15] = 1f;
        }
    }

    // ------------------------------------------------------------------ 模型

    /** 頂點格式跟場景其他東西一樣（一個頂點 [vs] 個數字：位置 3、法線 3、貼圖座標 2，後面補 1）。貼圖左半是正面、右半是反面。 */
    static float[] mesh(int n, int vs) {
        float[] o = new float[n * 12 * vs];
        int k = 0;
        for (int i = 0; i < n; i++) {
            double a = i / (double) n * 2 * Math.PI, b = (i + 1) / (double) n * 2 * Math.PI;
            for (int up = 1; up >= -1; up -= 2) {
                double[][] tri = {{0, a}, {1, a}, {1, b}};
                for (double[] t : tri)
                    k = put(o, k, vs, Math.cos(t[1]) * t[0] * CR, up * CT, Math.sin(t[1]) * t[0] * CR, 0, up, 0, (up > 0 ? 0.25 : 0.75) + Math.cos(t[1]) * t[0] * 0.245, 0.5 + up * Math.sin(t[1]) * t[0] * 0.49);
            }
            // 邊緣一格一格的齒紋
            double[][] rim = {{a, -CT, -0.5}, {b, -CT, 0.5}, {b, CT, 0.5}, {a, -CT, -0.5}, {b, CT, 0.5}, {a, CT, -0.5}};
            for (double[] r : rim)
                k = put(o, k, vs, Math.cos(r[0]) * CR, r[1], Math.sin(r[0]) * CR, Math.cos(r[0] + r[2]), 0, Math.sin(r[0] + r[2]), 0.5 + 0.015 * Math.cos(r[0] * n / 2), 0.02);
        }
        return o;
    }

    private static int put(float[] o, int k, int vs, double x, double y, double z, double nx, double ny, double nz, double u, double v) {
        o[k] = (float) x;
        o[k + 1] = (float) y;
        o[k + 2] = (float) z;
        o[k + 3] = (float) nx;
        o[k + 4] = (float) ny;
        o[k + 5] = (float) nz;
        o[k + 6] = (float) u;
        o[k + 7] = (float) v;
        for (int i = 8; i < vs; i++) o[k + i] = 1f;
        return k + vs;
    }

    // ------------------------------------------------------------------ 表面貼圖

    private static double fract(double x) {
        return x - Math.floor(x);
    }

    private static double hash(double x, double y) {
        return fract(Math.sin(x * 127.1 + y * 311.7) * 43758.5453);
    }

    private static double noise(double x, double y) {
        double i = Math.floor(x), j = Math.floor(y), f = x - i, g = y - j;
        f = f * f * (3 - 2 * f);
        g = g * g * (3 - 2 * g);
        double a = hash(i, j), b = hash(i + 1, j), c = hash(i, j + 1), d = hash(i + 1, j + 1);
        return (a + (b - a) * f) * (1 - g) + (c + (d - c) * f) * g;
    }

    private static double ss(double a, double b, double x) {
        double t = Math.min(1, Math.max(0, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    /** 方框模糊（橫直各掃一次）；只在同一面裡取樣，兩面不互相滲。 */
    private static float[] blur(float[] a, int n, int r) {
        if (r < 1) return a;
        int w = 2 * n;
        float[] t = new float[w * n];
        for (int y = 0; y < n; y++)
            for (int x = 0; x < w; x++) {
                int x0 = x < n ? 0 : n, lo = Math.max(x0, x - r), hi = Math.min(x0 + n - 1, x + r);
                float s = 0;
                for (int i = lo; i <= hi; i++) s += a[y * w + i];
                t[y * w + x] = s / (hi - lo + 1);
            }
        for (int y = 0; y < n; y++) {
            int lo = Math.max(0, y - r), hi = Math.min(n - 1, y + r);
            for (int x = 0; x < w; x++) {
                float s = 0;
                for (int i = lo; i <= hi; i++) s += t[i * w + x];
                a[y * w + x] = s / (hi - lo + 1);
            }
        }
        return a;
    }

    /** 一面的圖案（白色＝凸起）：外圈、一圈珠點、中間一個大字。 */
    private static void face(Canvas c, float ox, int n, String ch) {
        float k = n / 100f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4.2f * k);
        c.drawCircle(ox + 50f * k, 50f * k, 47f * k, p);
        p.setStrokeWidth(1.1f * k);
        c.drawCircle(ox + 50f * k, 50f * k, 33.5f * k, p);          // 字外面再圍一圈細線
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 60; i++) {
            double a = i / 60.0 * 2 * Math.PI;
            c.drawCircle(ox + 50f * k + (float) Math.cos(a) * 40.5f * k, 50f * k + (float) Math.sin(a) * 40.5f * k, 0.95f * k, p);
        }
        p.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(46f * k);
        p.setFakeBoldText(true);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(ch, ox + 50f * k, 50f * k - (fm.ascent + fm.descent) * 0.5f, p);
    }

    /**
     * 金幣表面全部用算的：圖案 → 高低 → 每一點的朝向。貼圖（寬 2n、高 n）存：左右傾斜、前後傾斜、凹處多暗、多粗糙。
     * 背景執行緒叫。
     */
    static ByteBuffer bake(int n) {
        int w = 2 * n;
        Bitmap bm = Bitmap.createBitmap(w, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        c.drawColor(0xFF000000);
        face(c, 0, n, "正");
        face(c, n, n, "反");
        int[] px = new int[w * n];
        bm.getPixels(px, 0, w, 0, 0, w, n);
        bm.recycle();
        float[] m = new float[w * n];
        for (int i = 0; i < m.length; i++) m[i] = ((px[i] >> 16) & 255) / 255f;
        float k = n / 100f;
        // 兩層柔邊疊起來，邊緣才是斜的
        float[] a = blur(m.clone(), n, Math.round(1.5f * k)), b = blur(m.clone(), n, Math.max(1, Math.round(0.45f * k))), h = new float[w * n];
        for (int i = 0; i < h.length; i++) h[i] = Math.min(1f, 0.55f * a[i] + 0.7f * b[i]);
        blur(h, n, 1);
        float[] wide = blur(h.clone(), n, Math.round(3f * k)), relief = h.clone();
        for (int y = 0; y < n; y++)
            for (int x = 0; x < w; x++) {          // 表面細節：壓鑄時往外流的放射細紋、鎚痕、用久的細刮痕
                double fx = (x % n) / (double) n - 0.5, fy = y / (double) n - 0.5, r = Math.hypot(fx, fy), ang = Math.atan2(fy, fx);
                int i = y * w + x, id = x < n ? 0 : 31;
                double field = 1 - 0.7 * relief[i];
                double flow = noise(ang * 46 + id, r * 7) - 0.5, hammer = noise(fx * 26 + id, fy * 26) - 0.5;
                double scratch = ss(0.86, 0.97, noise((fx * 0.8 + fy) * 120 + id, (fx - fy * 0.8) * 5)) + ss(0.88, 0.98, noise((fx - fy * 0.5) * 110, (fx * 0.5 + fy) * 4 + id));
                h[i] += (float) (field * (flow * 0.035 * ss(0.03, 0.2, r) + hammer * 0.018) - scratch * 0.03);
            }
        ByteBuffer out = ByteBuffer.allocateDirect(w * n * 4).order(ByteOrder.nativeOrder());
        float s = n / 110f;
        for (int y = 0; y < n; y++)
            for (int x = 0; x < w; x++) {
                int i = y * w + x, x0 = x < n ? 0 : n, x1 = x0 + n - 1;
                int xl = Math.max(x0, x - 1), xr = Math.min(x1, x + 1), yu = Math.max(0, y - 1), yd = Math.min(n - 1, y + 1);
                double nx = (h[y * w + xl] - h[y * w + xr]) * s, nz = (h[yu * w + x] - h[yd * w + x]) * s, l = Math.sqrt(nx * nx + nz * nz + 1);
                nx /= l;
                nz /= l;
                out.put((byte) Math.round(127.5 + nx * 127.5));
                out.put((byte) Math.round(127.5 + nz * 127.5));
                out.put((byte) Math.round(255 * Math.min(1, Math.max(0.3, 0.86 + (relief[i] - wide[i]) * 1.5))));
                out.put((byte) Math.round(255 * Math.min(1, Math.max(0, 0.5 - 0.32 * relief[i] + 0.12 * (noise(x / 9.0, y / 9.0) - 0.5)))));
            }
        out.position(0);
        return out;
    }

    // ------------------------------------------------------------------ 著色器

    // 金幣：反射四周的燈光（不是單純上色），加上放射細紋在光下轉動的光芒
    static final String VS = "attribute vec3 aPos;attribute vec3 aNor;attribute vec2 aUV;uniform mat4 uVP;uniform mat4 uM;uniform vec3 uEye;"
            + "varying vec3 vN;varying vec3 vT;varying vec3 vB;varying vec3 vV;varying vec3 vP;varying vec2 vUV;varying float vF;"
            + "void main(){vec4 w=uM*vec4(aPos,1.0);vV=uEye-w.xyz;vN=(uM*vec4(aNor,0.0)).xyz;vF=aNor.y;vT=(uM*vec4(1.0,0.0,0.0,0.0)).xyz;vB=(uM*vec4(0.0,0.0,aNor.y,0.0)).xyz;"
            + "vP=vec3(aPos.x,0.0,aPos.z*aNor.y);vUV=aUV;gl_Position=uVP*w;}";
    static final String FS = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
            + "varying vec3 vN;varying vec3 vT;varying vec3 vB;varying vec3 vV;varying vec3 vP;varying vec2 vUV;varying float vF;uniform sampler2D uTex;uniform vec3 uLight;"
            + "float box(vec3 r,vec3 d,float a,float b){return smoothstep(a,b,dot(r,normalize(d)));}"
            + "vec3 room(vec3 r,float k){vec3 c=mix(vec3(0.16,0.09,0.05),vec3(0.62,0.6,0.56),smoothstep(-0.4,1.0,r.y));"
            + "c+=vec3(2.5,2.4,2.2)*box(r,vec3(-0.34,0.84,-0.5),0.95-k*0.35,1.0);c+=vec3(1.2,1.16,1.1)*box(r,vec3(0.8,0.5,-0.3),0.9-k*0.4,0.99);c+=vec3(0.8,0.72,0.6)*box(r,vec3(0.1,0.45,0.9),0.8-k*0.4,1.0);"
            + "return c*(1.0-0.45*smoothstep(0.22,0.0,abs(r.y-0.32))*(1.0-k));}"
            + "void main(){vec3 v=normalize(vV);vec3 n=normalize(vN);float ao=0.8;float k=0.28;float face=step(0.5,abs(vF));vec3 T=normalize(vT);vec3 B=normalize(vB+vec3(1e-5));"
            + "if(face>0.5){vec4 t=texture2D(uTex,vUV);vec2 d=t.rg*2.0-1.0;n=normalize(T*d.x+B*d.y+n*sqrt(max(0.05,1.0-dot(d,d))));ao=t.b;k=t.a;}"
            + "vec3 gold=vec3(1.0,0.47,0.07);vec3 r=reflect(-v,n);vec3 h=normalize(uLight+v);float f=pow(clamp(1.0-max(dot(n,v),0.0),0.0,1.0),5.0);vec3 F=mix(gold,vec3(1.0,0.86,0.5),f);"
            + "vec3 c=F*room(r,k)*ao;float ndl=max(dot(n,uLight),0.0);c+=gold*vec3(1.0,0.9,0.7)*ndl*0.6*ao;"
            + "c+=F*vec3(4.2,4.0,3.6)*pow(max(dot(n,h),0.0),mix(320.0,50.0,k))*step(0.001,ndl);"
            + "if(face>0.5){vec3 q=T*vP.x+B*vP.z;float l=length(vP.xz);q/=max(l,0.001);float a=dot(h,q);c+=F*vec3(2.6,2.4,2.0)*exp(-a*a/0.014)*smoothstep(0.05,0.3,l)*ndl*(0.25+k)*ao;}"
            + "c=c/(1.0+c*0.62);c=sqrt(max(c,0.0));c=mix(vec3(dot(c,vec3(0.3,0.59,0.11))),c,1.12);gl_FragColor=vec4(clamp(c,0.0,1.0),1.0);}";
}
