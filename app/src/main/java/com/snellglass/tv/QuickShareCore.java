package com.snellglass.tv;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Quick Share（舊名 Nearby Share）傳送端的協定核心：只送一個網址、只走區網 TCP。
 * 不碰任何 android.*，這樣才能在電腦上直接用 JVM 測。
 *
 * 一條連線由外到內包了好幾層：
 * <pre>
 * 4 位元組長度 → SecureMessage（AES-CBC＋HMAC）→ DeviceToDeviceMessage（序號）
 *   → OfflineFrame（連線層）→ PayloadTransfer（分塊）→ Frame（分享層：介紹、接受、拒絕）
 * </pre>
 * 握手完成之前沒有 SecureMessage 那兩層。
 *
 * 依據：grishka/NearDrop 的 PROTOCOL.md，以及 google/nearby、google/ukey2（Apache-2.0）的 proto 定義。
 * protobuf 自己手寫，因為只用到十幾個欄位，不值得帶進整個函式庫。
 */
final class QuickShareCore {
    static final Charset UTF8 = Charset.forName("UTF-8");
    /** SHA-256("NearbySharing") 的前三個位元組，mDNS 服務名稱裡用來認「這是 Quick Share」。 */
    private static final byte[] SERVICE = {(byte) 0xFC, (byte) 0x9F, 0x5E};
    private static final SecureRandom RND = new SecureRandom();

    /** 連線層（OfflineFrame）的類型；內容放在「類型＋1」號欄位。 */
    private static final int CONN_REQUEST = 1, CONN_RESPONSE = 2, PAYLOAD = 3, UPGRADE = 4, KEEP_ALIVE = 5, DISCONNECT = 6;
    /** 分享層（Frame）的類型；同樣放在「類型＋1」號欄位。 */
    private static final int INTRO = 1, RESPONSE = 2, KEY_ENC = 3, KEY_RESULT = 4, CANCEL = 6;

    private static final int CONNECT_MS = 6000, STEP_MS = 15000, USER_MS = 70000, FINISH_MS = 5000, ALIVE_MS = 5000;
    /** 我們只會收到控制訊息，超過這個大小一定是壞掉或惡意的。 */
    private static final int MAX_FRAME = 1 << 20;

    private QuickShareCore() {
    }

    /** 失敗；message 就是給使用者看的那句話。 */
    static final class Fail extends IOException {
        Fail(String msg) {
            super(msg);
        }
    }

    interface Listener {
        /** 已經把要送的東西告訴手機，等使用者按接受。pin＝兩邊畫面都會顯示的四位數。 */
        void waiting(String pin);
    }

    // ───────────── protobuf ─────────────

    /** 寫 protobuf：只有 varint 和「帶長度的位元組」兩種，這個協定用到的就這些。 */
    static final class Pb {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();

        private void raw(long v) {
            while ((v & ~0x7FL) != 0) {
                o.write((int) (v & 0x7F) | 0x80);
                v >>>= 7;
            }
            o.write((int) v);
        }

        Pb num(int field, long v) {
            raw((long) field << 3);
            raw(v);
            return this;
        }

        Pb bytes(int field, byte[] b) {
            raw((long) field << 3 | 2);
            raw(b.length);
            o.write(b, 0, b.length);
            return this;
        }

        Pb str(int field, String s) {
            return bytes(field, s.getBytes(UTF8));
        }

        Pb msg(int field, Pb m) {
            return bytes(field, m.done());
        }

        byte[] done() {
            return o.toByteArray();
        }
    }

    /** 讀 protobuf：拆成「欄位編號 → 值」，同一欄出現多次留最後一個（規格如此）；不認得的欄位照收不管。 */
    static final class In {
        private final Map<Integer, Object> f = new HashMap<>();
        private final byte[] b;
        private int p;

        In(byte[] b) throws IOException {
            this.b = b;
            while (p < b.length) {
                long tag = raw();
                int field = (int) (tag >>> 3), wire = (int) (tag & 7);
                if (wire == 0) f.put(field, raw());
                else if (wire == 1) skip(8);
                else if (wire == 5) skip(4);
                else if (wire == 2) {
                    long n = raw();
                    if (n < 0 || n > b.length - p) throw new IOException("protobuf 長度不對");
                    f.put(field, Arrays.copyOfRange(b, p, p += (int) n));
                } else throw new IOException("protobuf 型別不對");
            }
        }

        private void skip(int n) throws IOException {
            if (n > b.length - p) throw new IOException("protobuf 不完整");
            p += n;
        }

        private long raw() throws IOException {
            long v = 0;
            for (int s = 0; s < 64; s += 7) {
                if (p >= b.length) throw new IOException("protobuf 不完整");
                byte c = b[p++];
                v |= (long) (c & 0x7F) << s;
                if (c >= 0) return v;
            }
            throw new IOException("protobuf 數字太長");
        }

        long num(int field, long def) {
            Object v = f.get(field);
            return v instanceof Long ? (Long) v : def;
        }

        byte[] bytes(int field) {
            Object v = f.get(field);
            return v instanceof byte[] ? (byte[]) v : new byte[0];
        }

        In msg(int field) throws IOException {
            return new In(bytes(field));
        }
    }

    // ───────────── 密碼學 ─────────────

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RND.nextBytes(b);
        return b;
    }

    static byte[] hash(String alg, byte[] in) throws GeneralSecurityException {
        return MessageDigest.getInstance(alg).digest(in);
    }

    static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    /** HKDF-SHA256（RFC 5869），固定輸出 32 位元組，所以 Expand 只要一輪。 */
    static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info) throws GeneralSecurityException {
        return hmac(hmac(salt, ikm), info, new byte[]{1});
    }

    static byte[] ascii(String s) {
        return s.getBytes(UTF8);
    }

    /**
     * 由 UKEY2 的驗證字串算出畫面上的四位數。位元組要當成有號數（Android 原本是 Java 寫的），
     * 當成無號數算出來會和手機顯示的不一樣。
     */
    static String pin(byte[] auth) {
        int h = 0, m = 1;
        for (byte b : auth) {
            h = (h + b * m) % 9973;
            m = m * 31 % 9973;
        }
        h = Math.abs(h);
        return "" + h / 1000 + h / 100 % 10 + h / 10 % 10 + h % 10;
    }

    /** 握手完成後的金鑰。 */
    static final class Keys {
        final byte[] auth, sendEnc, sendMac, recvEnc, recvMac;

        /** @param x ECDH 算出的共同值；@param m1 ClientInit、m2 ServerInit，都是含外框、不含 4 位元組長度的原始內容。 */
        Keys(byte[] x, byte[] m1, byte[] m2) throws GeneralSecurityException {
            // ukey2 的說明沒寫，但程式裡 ECDH 的結果會先過一次 SHA-256
            byte[] dhs = hash("SHA-256", x);
            byte[] info = Arrays.copyOf(m1, m1.length + m2.length);
            System.arraycopy(m2, 0, info, m1.length, m2.length);
            auth = hkdf(dhs, ascii("UKEY2 v1 auth"), info);
            byte[] next = hkdf(dhs, ascii("UKEY2 v1 next"), info);
            byte[] d2d = hash("SHA-256", ascii("D2D")), sm = hash("SHA-256", ascii("SecureMessage"));
            byte[] me = hkdf(next, d2d, ascii("client")), peer = hkdf(next, d2d, ascii("server"));
            sendEnc = hkdf(me, sm, ascii("ENC:2"));
            sendMac = hkdf(me, sm, ascii("SIG:1"));
            recvEnc = hkdf(peer, sm, ascii("ENC:2"));
            recvMac = hkdf(peer, sm, ascii("SIG:1"));
        }
    }

    /** 對方的公鑰。Android 的 KeyFactory 不一定檢查點在不在曲線上，自己驗。 */
    private static ECPublicKey parseKey(byte[] generic, ECParameterSpec spec) throws IOException, GeneralSecurityException {
        In k = new In(generic), ec = k.msg(2);
        if (k.num(1, 0) != 1) throw new GeneralSecurityException("不是 P-256 公鑰");
        BigInteger x = new BigInteger(1, ec.bytes(1)), y = new BigInteger(1, ec.bytes(2));
        BigInteger q = ((ECFieldFp) spec.getCurve().getField()).getP();
        BigInteger r = x.multiply(x).add(spec.getCurve().getA()).multiply(x).add(spec.getCurve().getB());
        if (x.compareTo(q) >= 0 || y.compareTo(q) >= 0 || y.multiply(y).subtract(r).mod(q).signum() != 0)
            throw new GeneralSecurityException("公鑰不在曲線上");
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));
    }

    // ───────────── 裝置資訊與廣播 ─────────────

    /** 手機廣播的裝置資訊（mDNS TXT 的 n 欄）。 */
    static final class Info {
        /** 手機沒開放給所有人：不帶名稱，連過去也會被擋。 */
        boolean hidden;
        /** 沒有名稱就是空字串。 */
        String name = "";
    }

    /** 我們自己的裝置資訊。中間 16 個位元組原本是給聯絡人認人用的，用不到，放亂數。 */
    static byte[] endpointInfo(String name) {
        byte[] n = name.getBytes(UTF8);
        int len = n.length;
        if (len > 100) {            // 整段上限 131 位元組；切的時候不能切在一個字中間
            len = 100;
            while (len > 0 && (n[len] & 0xC0) == 0x80) len--;
        }
        byte[] o = new byte[18 + len];
        System.arraycopy(random(16), 0, o, 1, 16);
        // o[0]＝0：第 0 版、看得到、裝置類型不明（定義裡沒有電視）
        o[17] = (byte) len;
        System.arraycopy(n, 0, o, 18, len);
        return o;
    }

    /** 看不懂就回傳 null。 */
    static Info parseInfo(byte[] b) {
        if (b == null || b.length < 17) return null;
        Info i = new Info();
        i.hidden = (b[0] & 0x10) != 0;
        if (!i.hidden && b.length > 18) {
            int n = b[17] & 0xFF;
            if (18 + n > b.length) return null;
            i.name = new String(b, 18, n, UTF8);
        }
        return i;
    }

    /** mDNS 服務名稱是不是 Quick Share 的：版本＋類型 1、代號 4、服務代碼 3 個位元組。 */
    static boolean isQuickShare(String serviceName) {
        byte[] b = unbase64(serviceName);
        return b != null && b.length >= 8 && (b[0] & 0xE0) == 0x20
                && b[5] == SERVICE[0] && b[6] == SERVICE[1] && b[7] == SERVICE[2];
    }

    /** 解網址安全版 base64。java.util.Base64 要 Android 8 才有，android.util 又不能在電腦上測。 */
    static byte[] unbase64(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52
                    : c == '-' || c == '+' ? 62 : c == '_' || c == '/' ? 63 : -1;
            if (v < 0) return null;
            acc = acc << 6 | v;
            bits += 6;
            if (bits >= 8) o.write(acc >> (bits -= 8));
        }
        return o.toByteArray();
    }

    /** 藍牙喚醒廣播（服務 0xFE2C）的內容：手機平常不發 mDNS，收到這個才開始發。 */
    static byte[] beacon() {
        byte[] b = new byte[24];
        b[0] = (byte) 0xFC;
        b[1] = 0x12;
        b[2] = (byte) 0x8E;
        b[3] = 0x01;
        b[4] = 0x42;
        System.arraycopy(random(10), 0, b, 14, 10);
        return b;
    }

    /** 手機上顯示的標題：網址的主機名稱。不用 java.net.URI，因為它遇到中文網址會丟例外。 */
    /** 手機接收畫面上那一行字：有標題用標題（太長就截掉），沒有就用網址的主機名稱。 */
    static String shown(String title, String url) {
        String t = title == null ? "" : title.replace('\n', ' ').replace('\u3000', ' ').trim();
        if (t.isEmpty()) return title(url);
        if (t.codePointCount(0, t.length()) <= 40) return t;
        return t.substring(0, t.offsetByCodePoints(0, 39)) + "…";
    }

    static String title(String url) {
        int a = url.indexOf("://");
        a = a < 0 ? 0 : a + 3;
        int e = a;
        while (e < url.length() && "/?#".indexOf(url.charAt(e)) < 0) e++;
        String h = url.substring(a, e);
        h = h.substring(h.lastIndexOf('@') + 1);
        return h.isEmpty() ? url : h;
    }

    // ───────────── 傳送 ─────────────

    /** 一次傳送。send 會卡住呼叫的執行緒；另一條執行緒可以叫 cancel 中斷。 */
    static final class Sender {
        private final String device, url, title;
        private final Listener ev;
        private final Map<Long, ByteArrayOutputStream> parts = new HashMap<>();
        private Socket sock;
        private DataInputStream in;
        private OutputStream out;
        private Keys keys;
        private int sendSeq, recvSeq;
        private long urlId;
        private volatile boolean cancelled, closed;

        Sender(String device, String url, String title, Listener ev) {
            this.title = title;
            this.device = device == null || device.isEmpty() ? "Android TV" : device;
            this.url = url;
            this.ev = ev;
        }

        void cancel() {
            cancelled = true;
            close();
        }

        private synchronized void close() {
            closed = true;
            notifyAll();
            try {
                if (sock != null) sock.close();
            } catch (IOException ignored) {
            }
        }

        /** 回傳 Share.DONE 或 Share.REJECTED；其他情況丟 Fail。 */
        int send(String host, int port) throws Fail {
            boolean connected = false, asked = false;
            try {
                synchronized (this) {
                    if (cancelled) throw new Fail("已取消");
                    sock = new Socket();
                }
                sock.connect(new InetSocketAddress(host, port), CONNECT_MS);
                connected = true;
                sock.setTcpNoDelay(true);
                in = new DataInputStream(sock.getInputStream());
                out = sock.getOutputStream();
                handshake();
                keepAlive();
                pairedKeys();
                introduce();
                asked = true;
                ev.waiting(pin(keys.auth));
                if (!accepted()) return Share.REJECTED;
                payload(urlId, url.getBytes(UTF8));
                finish();
                return Share.DONE;
            } catch (Fail e) {
                throw cancelled ? new Fail("已取消") : e;
            } catch (SocketTimeoutException e) {
                throw new Fail(cancelled ? "已取消" : !connected ? "連不上手機" : asked ? "手機上沒有按接受" : "手機沒有回應");
            } catch (IOException e) {
                throw new Fail(cancelled ? "已取消" : !connected ? "連不上手機" : "和手機的連線中斷了");
            } catch (GeneralSecurityException | RuntimeException e) {
                throw new Fail(cancelled ? "已取消" : "和手機的加密連線沒有成功");
            } finally {
                close();
            }
        }

        /** 連線請求、UKEY2 金鑰交換、互相說「接受連線」。到這裡都是明文。 */
        private void handshake() throws IOException, GeneralSecurityException {
            long end = after(STEP_MS);
            String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
            StringBuilder id = new StringBuilder();
            for (int i = 0; i < 4; i++) id.append(abc.charAt(RND.nextInt(abc.length())));
            writeRaw(offline(CONN_REQUEST, new Pb().str(1, id.toString()).str(2, device).num(4, RND.nextInt() & 0x7FFFFFFF)
                    .num(5, 5)                          // 只支援 WIFI_LAN，手機就不會要求換到 Wi-Fi Direct 或藍牙
                    .bytes(6, endpointInfo(device)).num(8, ALIVE_MS).num(9, 30000)));

            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), RND);
            KeyPair kp = g.generateKeyPair();
            ECPublicKey pub = (ECPublicKey) kp.getPublic();
            Pb point = new Pb().bytes(1, pub.getW().getAffineX().toByteArray()).bytes(2, pub.getW().getAffineY().toByteArray());
            // ClientFinish 要先做好：ClientInit 裡放的是它整個（含外框）的 SHA-512，之後不能反悔
            byte[] fin = ukey(4, new Pb().bytes(1, new Pb().num(1, 1).msg(2, point).done()));
            byte[] m1 = ukey(2, new Pb().num(1, 1).bytes(2, random(32))
                    .msg(3, new Pb().num(1, 100).bytes(2, hash("SHA-512", fin)))
                    .str(4, "AES_256_CBC-HMAC_SHA256"));
            writeRaw(m1);

            byte[] m2 = readRaw(end);
            In u = new In(m2), si = u.msg(2);
            if (u.num(1, 0) != 3 || si.num(1, 0) != 1 || si.bytes(2).length != 32 || si.num(3, 0) != 100)
                throw new GeneralSecurityException("ServerInit 不對");
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(kp.getPrivate());
            ka.doPhase(parseKey(si.bytes(4), pub.getParams()), true);
            Keys k = new Keys(ka.generateSecret(), m1, m2);
            writeRaw(fin);

            // 兩邊各送一次「接受連線」。先送，不等對方，免得兩邊互等
            writeRaw(offline(CONN_RESPONSE, new Pb().num(1, 0).num(3, 1).msg(4, new Pb().num(1, 1))));
            In r;
            do r = new In(readRaw(end)).msg(2); while (r.num(1, 0) != CONN_RESPONSE);
            In c = r.msg(3);
            if (c.num(3, c.num(1, 0) == 0 ? 1 : 2) != 1) throw new Fail("手機拒絕連線");
            synchronized (this) {
                keys = k;               // 從這裡開始，兩個方向都加密
            }
        }

        /** 每 5 秒說一聲還在。等使用者按接受可能要很久，沒有這個手機會以為我們當掉而斷線。 */
        private void keepAlive() {
            Thread t = new Thread(() -> {
                try {
                    synchronized (this) {
                        for (long next = after(ALIVE_MS); !closed; ) {
                            long w = left(next);
                            if (w > 0) wait(w);
                            else {
                                secure(offline(KEEP_ALIVE, new Pb()));
                                next = after(ALIVE_MS);
                            }
                        }
                    }
                } catch (Exception ignored) {       // 連線真的斷了，主執行緒讀的時候就會知道
                }
            }, "quickshare-alive");
            t.setDaemon(true);
            t.start();
        }

        /** 「是不是認識的人」：要 Google 帳號的憑證才答得出來，一律給亂數、回答「無法判斷」，手機就會改問使用者。 */
        private void pairedKeys() throws IOException, GeneralSecurityException {
            long end = after(STEP_MS);
            share(KEY_ENC, new Pb().bytes(1, random(72)).bytes(2, random(6)));
            if (next(end, KEY_ENC) == null) throw new Fail("手機取消了");
            share(KEY_RESULT, new Pb().num(1, 3).num(2, 1));
            In r = next(end, KEY_RESULT);
            if (r == null) throw new Fail("手機取消了");
            if (r.num(1, 0) == 2) throw new Fail("手機沒有開放接收，請把 Quick Share 設成「所有人」");
        }

        private void introduce() throws IOException, GeneralSecurityException {
            urlId = id();
            share(INTRO, new Pb().msg(2, new Pb().str(2, shown(title, url)).num(3, 2).num(4, urlId)
                    .num(5, url.getBytes(UTF8).length).num(6, id())));
        }

        /** 等使用者在手機上決定。 */
        private boolean accepted() throws IOException, GeneralSecurityException {
            In r = next(after(USER_MS), RESPONSE);
            int s = r == null ? 2 : (int) r.num(1, 0);
            if (s == 1) return true;
            if (s == 2) return false;
            throw new Fail(s == 3 ? "手機的空間不夠" : s == 4 ? "這支手機不能接收網址" : s == 5 ? "手機上沒有按接受" : "手機沒有收下");
        }

        /**
         * 送完等手機自己掛斷，它收好了才會掛；太早關連線，最後一段可能還沒被讀走。
         * 等不到也算送到：資料已經交給手機的系統，只是它沒有馬上收尾。
         */
        private void finish() throws IOException, GeneralSecurityException {
            long end = after(FINISH_MS);
            try {
                for (; ; ) {
                    In f = frame(end);
                    int type = (int) f.num(1, 0);
                    if (type == DISCONNECT) return;
                    In p = f.msg(4);
                    if (type == PAYLOAD && p.num(1, 1) == 2 && p.msg(2).num(1, 0) == urlId) {
                        long e = p.msg(4).num(1, 0);
                        if (e == 1 || e == 2) throw new Fail("手機沒有收完");
                    }
                }
            } catch (Fail e) {
                throw e;
            } catch (IOException e) {
                if (cancelled) throw e;
            }
            try {
                secure(offline(DISCONNECT, new Pb()));
            } catch (IOException ignored) {
            }
        }

        // ── 分享層 ──

        private void share(int type, Pb body) throws IOException, GeneralSecurityException {
            payload(id(), new Pb().num(1, 1).msg(2, new Pb().num(1, type).msg(type + 1, body)).done());
        }

        /** 讀到指定類型的分享訊息為止，其他的略過；對方取消就回傳 null。 */
        private In next(long end, int want) throws IOException, GeneralSecurityException {
            for (; ; ) {
                In f = frame(end);
                int type = (int) f.num(1, 0);
                if (type == DISCONNECT) throw new EOFException();
                if (type != PAYLOAD) continue;
                In p = f.msg(4), h = p.msg(2), c = p.msg(3);
                if (p.num(1, 1) != 1 || h.num(2, 0) != 1) continue;     // 只看 BYTES 資料
                long id = h.num(1, 0);
                ByteArrayOutputStream o = parts.get(id);
                if (o == null) {
                    if (parts.size() > 16) throw new IOException("沒收完的訊息太多");
                    parts.put(id, o = new ByteArrayOutputStream());
                }
                byte[] b = c.bytes(3);
                if (o.size() + b.length > MAX_FRAME) throw new IOException("訊息太大");
                o.write(b, 0, b.length);
                if ((c.num(1, 0) & 1) == 0) continue;                   // 還有下一塊
                parts.remove(id);
                In v = new In(o.toByteArray()).msg(2);
                int t = (int) v.num(1, 0);
                if (t == CANCEL) return null;
                if (t == want) return v.msg(t + 1);
            }
        }

        // ── 連線層 ──

        private static byte[] offline(int type, Pb body) {
            return new Pb().num(1, 1).msg(2, new Pb().num(1, type).msg(type + 1, body)).done();
        }

        /** 照 Android 的習慣分兩段送：第一段是全部內容，第二段是空的、只帶「最後一塊」記號。 */
        private void payload(long id, byte[] b) throws IOException, GeneralSecurityException {
            for (int last = 0; last < 2; last++)
                secure(offline(PAYLOAD, new Pb().num(1, 1).msg(2, new Pb().num(1, id).num(2, 1).num(3, b.length))
                        .msg(3, new Pb().num(1, last).num(2, last * b.length).bytes(3, last == 0 ? b : new byte[0]))));
        }

        /** 讀一個連線層的訊息；保持連線與換頻道的要求在這裡就回掉。 */
        private In frame(long end) throws IOException, GeneralSecurityException {
            for (; ; ) {
                In f = new In(unsecure(readRaw(end))).msg(2);
                int type = (int) f.num(1, 0);
                if (type == KEEP_ALIVE) {
                    In k = f.msg(6);
                    if (k.num(1, 0) == 0) secure(offline(KEEP_ALIVE, new Pb().num(1, 1).num(2, k.num(2, 0))));
                } else if (type == UPGRADE) {
                    In up = f.msg(5);           // 手機想換到別的頻道：回「換不了」，它就會留在原本的連線
                    if (up.num(1, 0) == 1)
                        secure(offline(UPGRADE, new Pb().num(1, 5).msg(2, new Pb().num(1, up.msg(2).num(1, 0)))));
                } else return f;
            }
        }

        // ── 加密層 ──

        /** 加密後送出。序號和寫入要一起鎖：保持連線的執行緒也會送，順序亂了對方會當成被竄改。 */
        private synchronized void secure(byte[] msg) throws IOException, GeneralSecurityException {
            byte[] iv = random(16);
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys.sendEnc, "AES"), new IvParameterSpec(iv));
            byte[] body = c.doFinal(new Pb().bytes(1, msg).num(2, ++sendSeq).done());
            // 簽章 HMAC_SHA256＝1、加密 AES_256_CBC＝2；公開資訊是 DEVICE_TO_DEVICE_MESSAGE＝13、第 1 版
            Pb head = new Pb().num(1, 1).num(2, 2).bytes(5, iv).msg(6, new Pb().num(1, 13).num(2, 1));
            byte[] hb = new Pb().msg(1, head).bytes(2, body).done();
            writeRaw(new Pb().bytes(1, hb).bytes(2, hmac(keys.sendMac, hb)).done());
        }

        private byte[] unsecure(byte[] b) throws IOException, GeneralSecurityException {
            In s = new In(b);
            byte[] hb = s.bytes(1);
            if (!MessageDigest.isEqual(hmac(keys.recvMac, hb), s.bytes(2))) throw new GeneralSecurityException("簽章不對");
            In m = new In(hb);
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keys.recvEnc, "AES"), new IvParameterSpec(m.msg(1).bytes(5)));
            In d = new In(c.doFinal(m.bytes(2)));
            if (d.num(2, 0) != ++recvSeq) throw new GeneralSecurityException("序號不對");
            return d.bytes(1);
        }

        // ── TCP 封包 ──

        private synchronized void writeRaw(byte[] b) throws IOException {
            byte[] o = new byte[4 + b.length];
            for (int i = 0; i < 4; i++) o[i] = (byte) (b.length >>> (24 - 8 * i));
            System.arraycopy(b, 0, o, 4, b.length);
            out.write(o);                       // 一次寫出去，長度和內容不要拆成兩個封包
            out.flush();
        }

        private byte[] readRaw(long end) throws IOException {
            long ms = left(end);
            if (ms <= 0) throw new SocketTimeoutException();
            sock.setSoTimeout((int) ms);
            int n = in.readInt();
            if (n < 0 || n > MAX_FRAME) throw new IOException("封包長度不對");
            byte[] b = new byte[n];
            in.readFully(b);
            return b;
        }

        private static byte[] ukey(int type, Pb body) {
            return new Pb().num(1, type).msg(2, body).done();
        }

        /** 用 nanoTime 算時限：電視開機後對時會讓系統時間跳動。 */
        private static long after(int ms) {
            return System.nanoTime() + ms * 1000000L;
        }

        private static long left(long end) {
            return (end - System.nanoTime() + 999999) / 1000000;
        }

        private static long id() {
            return RND.nextLong() & Long.MAX_VALUE;
        }
    }
}
