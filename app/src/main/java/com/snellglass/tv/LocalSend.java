package com.snellglass.tv;

import android.content.Context;
import android.net.wifi.WifiManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * LocalSend 協定（v2）的傳送端：只送一段文字（網址），不收東西。照公開的協定文件自己寫，沒有用它的程式碼。
 *
 * 找手機：往多點傳送位址喊一聲，區網裡開著 LocalSend 的裝置會回應（回到我們開的小 HTTP 埠，或一樣用多點傳送回）。
 * 送網址：一個 HTTP 請求就結束。「文字訊息」是一個 text/plain 的檔案、內容直接放在 preview 欄位，手機會跳出訊息畫面，
 * 使用者關掉之後回 204，不用再傳檔案本體。
 *
 * 手機預設用自簽憑證的 HTTPS。這裡不是關掉驗證，而是照協定釘住憑證：對方在探索時報上來的指紋就是憑證的 SHA-256，
 * 連線時拿到的憑證雜湊要一樣才放行。
 */
final class LocalSend implements Share.Engine {
    private static final String GROUP = "224.0.0.167", API = "/api/localsend/v2/";
    private static final int PORT = 53317;
    /** 這麼久沒回應就當它走了（每 4 秒喊一次，手機每次都會回）。 */
    private static final long GONE_MS = 14000;

    private final Context ctx;
    private final String name, fingerprint;
    private final Share.Events ev;
    private final HashMap<String, Share.Peer> peers = new HashMap<>();
    private final HashMap<String, Long> seen = new HashMap<>();
    private volatile boolean running;
    private volatile MulticastSocket udp;
    private volatile ServerSocket tcp;
    private WifiManager.MulticastLock lock;

    LocalSend(Context ctx, String deviceName, Share.Events ev) {
        this.ctx = ctx.getApplicationContext();
        this.name = deviceName;
        this.ev = ev;
        byte[] r = new byte[16];
        new SecureRandom().nextBytes(r);
        fingerprint = hex(r);          // 我們這邊走 HTTP，指紋只是一串亂數，用來認出自己喊的那一聲
    }

    @Override
    public synchronized void start() {
        if (running) return;
        running = true;
        try {
            // 有些電視的 Wi-Fi 預設把多點傳送濾掉，要先拿鎖才收得到
            WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                lock = wm.createMulticastLock("liuli-localsend");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Throwable ignored) {
        }
        new Thread(this::listen, "localsend-udp").start();
        new Thread(this::serve, "localsend-http").start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        close(udp);
        close(tcp);
        udp = null;
        tcp = null;
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Throwable ignored) {
        }
        lock = null;
        synchronized (peers) {
            peers.clear();
            seen.clear();
        }
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (Throwable ignored) {
        }
    }

    private JSONObject info(boolean announce, boolean withAnnounce) throws Exception {
        JSONObject o = new JSONObject();
        o.put("alias", name);
        o.put("version", "2.1");
        o.put("deviceModel", "Android TV");
        o.put("deviceType", "desktop");
        o.put("fingerprint", fingerprint);
        o.put("port", PORT);
        o.put("protocol", "http");
        o.put("download", false);
        if (withAnnounce) o.put("announce", announce);
        return o;
    }

    // ------------------------------------------------------------------ 找手機

    /** 多點傳送：定時喊一聲，順便收別人的回應與別人剛開 App 時喊的那一聲。 */
    private void listen() {
        MulticastSocket s = null;
        try {
            InetAddress group = InetAddress.getByName(GROUP);
            s = new MulticastSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT));
            s.setSoTimeout(1000);
            s.setTimeToLive(1);
            // 每一張有連線的網卡都加入（有線、無線都可能）
            java.util.ArrayList<NetworkInterface> nis = new java.util.ArrayList<>();
            for (Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces(); e != null && e.hasMoreElements(); ) {
                NetworkInterface ni = e.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback() || !ni.supportsMulticast()) continue;
                    s.joinGroup(new InetSocketAddress(group, PORT), ni);
                    nis.add(ni);
                } catch (Throwable ignored) {
                }
            }
            udp = s;
            byte[] buf = new byte[4096];
            long next = 0;
            while (running) {
                long now = System.currentTimeMillis();
                if (now >= next) {
                    next = now + 4000;
                    shout(s, group, nis, true);
                    sweep(now);
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.net.SocketTimeoutException t) {
                    continue;
                }
                try {
                    JSONObject o = new JSONObject(new String(p.getData(), p.getOffset(), p.getLength(), "UTF-8"));
                    if (meet(o, p.getAddress().getHostAddress()) && o.optBoolean("announce")) shout(s, group, nis, false);   // 對方剛上線：回一聲，它才看得到電視
                } catch (Throwable ignored) {      // 不是 LocalSend 的封包
                }
            }
        } catch (Throwable ignored) {
        } finally {
            close(s);
        }
    }

    private void shout(MulticastSocket s, InetAddress group, java.util.List<NetworkInterface> nis, boolean announce) {
        try {
            byte[] b = info(announce, true).toString().getBytes("UTF-8");
            for (NetworkInterface ni : nis) {
                try {
                    s.setNetworkInterface(ni);
                    s.send(new DatagramPacket(b, b.length, group, PORT));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 記下一台裝置；回傳 false＝是自己或資料不對。 */
    private boolean meet(JSONObject o, String host) {
        String fp = o.optString("fingerprint", "");
        if (fp.isEmpty() || fp.equals(fingerprint)) return false;
        String proto = "http".equals(o.optString("protocol")) ? "http" : "https";
        int port = o.optInt("port", PORT);
        Share.Peer p = new Share.Peer(Share.LOCALSEND, fp, o.optString("alias", ""), host, port, proto);
        boolean fresh;
        synchronized (peers) {
            Share.Peer old = peers.put(fp, p);
            seen.put(fp, System.currentTimeMillis());
            fresh = old == null || !old.name.equals(p.name) || !old.host.equals(p.host) || old.port != p.port;
        }
        if (fresh) ev.found(p);
        return true;
    }

    private void sweep(long now) {
        java.util.ArrayList<Share.Peer> gone = new java.util.ArrayList<>();
        synchronized (peers) {
            for (Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Long> e = it.next();
                if (now - e.getValue() > GONE_MS) {
                    Share.Peer p = peers.remove(e.getKey());
                    it.remove();
                    if (p != null) gone.add(p);
                }
            }
        }
        for (Share.Peer p : gone) ev.lost(p);
    }

    /** 小小的 HTTP 伺服器，只認 register：手機收到我們喊的那一聲，預設是用這個回應。其他路徑一律拒絕（電視不收東西）。 */
    private void serve() {
        ServerSocket ss = null;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(PORT));
            tcp = ss;
            while (running) {
                final Socket c = ss.accept();
                new Thread(() -> answer(c), "localsend-req").start();
            }
        } catch (Throwable ignored) {          // 埠被占用也沒關係：手機會改用多點傳送回應
        } finally {
            close(ss);
        }
    }

    private void answer(Socket c) {
        try {
            c.setSoTimeout(4000);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int w = 0, b;
            while (w != 0x0D0A0D0A && head.size() < 8192 && (b = in.read()) >= 0) {       // 讀到空行為止
                head.write(b);
                w = (w << 8) | b;
            }
            String h = head.toString("ISO-8859-1");
            int len = 0;
            for (String line : h.split("\r\n")) if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) len = Integer.parseInt(line.substring(15).trim());
            boolean reg = h.startsWith("POST " + API + "register");
            String body = "";
            int code = 403;
            if (reg && len > 0 && len <= 8192) {
                byte[] d = new byte[len];
                int got = 0, n;
                while (got < len && (n = in.read(d, got, len - got)) > 0) got += n;
                if (meet(new JSONObject(new String(d, 0, got, "UTF-8")), c.getInetAddress().getHostAddress())) {
                    body = info(false, false).toString();
                    code = 200;
                }
            }
            byte[] out = body.getBytes("UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(("HTTP/1.1 " + code + (code == 200 ? " OK" : " Forbidden") + "\r\nContent-Type: application/json\r\nContent-Length: " + out.length + "\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            os.write(out);
            os.flush();
        } catch (Throwable ignored) {
        } finally {
            close(c);
        }
    }

    // ------------------------------------------------------------------ 送網址

    @Override
    public void send(final Share.Peer p, final String url, String title) {          // LocalSend 的訊息只有內文，標題用不到
        new Thread(() -> push(p, url), "localsend-send").start();
    }

    private void push(Share.Peer p, String url) {
        ev.status(p, Share.CONNECTING, "");
        if (!"https".equals(p.extra)) {        // 明文 HTTP 系統預設不放行，也不值得為它開例外
            ev.status(p, Share.FAILED, "手機的 LocalSend 關了加密，請打開加密或改掃 QR code");
            return;
        }
        try {
            byte[] text = url.getBytes("UTF-8");
            JSONObject file = new JSONObject();
            file.put("id", "link");
            file.put("fileName", "link.txt");
            file.put("size", text.length);
            file.put("fileType", "text/plain");
            file.put("preview", url);
            JSONObject files = new JSONObject();
            files.put("link", file);
            JSONObject req = new JSONObject();
            req.put("info", info(false, false));
            req.put("files", files);

            HttpURLConnection c = open(p, "prepare-upload");
            c.setRequestProperty("Content-Type", "application/json");
            byte[] body = req.toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(body.length);
            c.getOutputStream().write(body);
            c.getOutputStream().flush();
            ev.status(p, Share.WAITING, "");          // 手機跳出訊息，等使用者按
            int code = c.getResponseCode();
            if (code == 200) {
                // 對方把它當成檔案收（舊版或設定不同）：照流程把內容傳過去
                JSONObject r = new JSONObject(new String(read(c.getInputStream()), "UTF-8"));
                String token = r.optJSONObject("files") == null ? "" : r.optJSONObject("files").optString("link", "");
                if (!token.isEmpty()) {
                    HttpURLConnection u = open(p, "upload?sessionId=" + enc(r.optString("sessionId")) + "&fileId=link&token=" + enc(token));
                    u.setRequestProperty("Content-Type", "text/plain");
                    u.setFixedLengthStreamingMode(text.length);
                    u.getOutputStream().write(text);
                    u.getOutputStream().flush();
                    int uc = u.getResponseCode();
                    u.disconnect();
                    if (uc / 100 != 2) {
                        ev.status(p, Share.FAILED, "傳送中斷了");
                        return;
                    }
                }
                ev.status(p, Share.DONE, "");
            } else if (code == 204) ev.status(p, Share.DONE, "");
            else if (code == 403) ev.status(p, Share.REJECTED, "");
            else if (code == 401) ev.status(p, Share.FAILED, "手機設了 PIN 碼，請改掃 QR code");
            else if (code == 409 || code == 429) ev.status(p, Share.FAILED, "手機正在忙，等一下再試");
            else ev.status(p, Share.FAILED, "手機沒有收下（" + code + "）");
            c.disconnect();
        } catch (javax.net.ssl.SSLException e) {
            ev.status(p, Share.FAILED, "無法確認手機的身分");
        } catch (java.net.SocketTimeoutException e) {
            ev.status(p, Share.FAILED, "手機沒有回應");
        } catch (Throwable e) {
            ev.status(p, Share.FAILED, "連不上手機");
        }
    }

    private static String enc(String s) throws Exception {
        return java.net.URLEncoder.encode(s, "UTF-8");
    }

    private static byte[] read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[2048];
        int n;
        while ((n = in.read(b)) > 0 && o.size() < 65536) o.write(b, 0, n);
        return o.toByteArray();
    }

    private HttpURLConnection open(final Share.Peer p, String path) throws Exception {
        String host = p.host.indexOf(':') >= 0 ? "[" + p.host + "]" : p.host;
        HttpURLConnection c = (HttpURLConnection) new URL(p.extra + "://" + host + ":" + p.port + API + path).openConnection();
        if (c instanceof HttpsURLConnection) {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new TrustManager[]{new Pin(p.id)}, null);
            ((HttpsURLConnection) c).setSSLSocketFactory(sc.getSocketFactory());
            ((HttpsURLConnection) c).setHostnameVerifier((h, s) -> true);      // 憑證沒有主機名稱；身分由上面釘住的指紋保證
        }
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(5000);
        c.setReadTimeout(90000);         // 等使用者在手機上按
        c.setUseCaches(false);
        return c;
    }

    /** 只認這一張憑證：雜湊要等於對方報上來的指紋。 */
    private static final class Pin implements X509TrustManager {
        private final String want;

        Pin(String fingerprint) {
            want = fingerprint;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                if (chain != null && chain.length > 0 && hex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())).equalsIgnoreCase(want)) return;
            } catch (Exception ignored) {
            }
            throw new CertificateException("fingerprint");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }
}
