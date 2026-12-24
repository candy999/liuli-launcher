package com.snellglass.tv;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelUuid;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 用 Quick Share 把網址送到同一個區網的 Android 手機（只傳送、只走區網）。協定在 {@link QuickShareCore}。
 *
 * 手機平常不會出現在區網上：要先收到藍牙的喚醒廣播，才開始用 mDNS 報自己的位址。所以兩件事一起做。
 * 電視不能發藍牙廣播時，手機要自己打開 Quick Share 的接收畫面才找得到。
 */
final class QuickShare implements Share.Engine {
    private static final String TYPE = "_FC9F5ED42C8A._tcp.";
    private static final ParcelUuid BEACON = ParcelUuid.fromString("0000fe2c-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final String name;
    private final Share.Events ev;
    private Finder finder;
    /** 進行中的傳送，stop() 要中斷它們。 */
    private final Set<QuickShareCore.Sender> sending = new HashSet<>();

    QuickShare(Context ctx, String deviceName, Share.Events ev) {
        this.ctx = ctx.getApplicationContext();
        this.name = deviceName;
        this.ev = ev;
    }

    /** 這台電視現在能不能發藍牙廣播（硬體支援而且藍牙開著）。Android 12 以上另外還要使用者准許，這裡不看。 */
    static boolean bleSupported(Context ctx) {
        return advertiser(ctx) != null;
    }

    private static BluetoothLeAdvertiser advertiser(Context ctx) {
        try {
            BluetoothManager m = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter a = m == null ? null : m.getAdapter();
            return a == null || !a.isEnabled() ? null : a.getBluetoothLeAdvertiser();
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    @Override
    public synchronized void start() {
        if (finder != null) return;
        finder = new Finder();
        finder.h.post(finder::open);
    }

    @Override
    public synchronized void stop() {
        if (finder != null) {
            finder.off = true;
            finder.h.post(finder::close);
            finder = null;
        }
        // 關 socket 不能在主執行緒做（嚴格模式會擋），另外開一條
        final QuickShareCore.Sender[] all = sending.toArray(new QuickShareCore.Sender[0]);
        sending.clear();
        if (all.length > 0) new Thread(() -> {
            for (QuickShareCore.Sender s : all) s.cancel();
        }, "quickshare-stop").start();
    }

    @Override
    public void send(final Share.Peer p, String url, String title) {
        final QuickShareCore.Sender s = new QuickShareCore.Sender(name, url, title, pin -> ev.status(p, Share.WAITING, pin));
        synchronized (this) {
            sending.add(s);
        }
        new Thread(() -> {
            int state;
            String info = "";
            ev.status(p, Share.CONNECTING, "");
            try {
                state = s.send(p.host, p.port);
            } catch (QuickShareCore.Fail e) {
                state = Share.FAILED;
                info = e.getMessage();
            }
            synchronized (this) {
                sending.remove(s);
            }
            ev.status(p, state, info);
        }, "quickshare-send").start();
    }

    /**
     * 找手機。每次 start 一個新的，所有狀態只在自己那條執行緒上動，不用上鎖；
     * 也因此回呼給畫面時身上沒有鎖，不會和畫面的鎖互卡。
     */
    private final class Finder implements NsdManager.DiscoveryListener {
        final Handler h;
        private final HandlerThread t = new HandlerThread("quickshare-find");
        /** 停了之後，還在路上的回呼一律不理。 */
        volatile boolean off;

        private final Map<String, Share.Peer> peers = new HashMap<>();
        private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
        /** 目前還在線上的服務名稱；查詢途中消失的，查到了也不算。 */
        private final Set<String> alive = new HashSet<>();
        private final Map<String, Integer> tries = new HashMap<>();
        /** 正在查的那一個；舊版 Android 一次只能查一個，查完才輪下一個。 */
        private NsdServiceInfo busy;
        /** 正在查的那一個的時限。 */
        private Runnable limit;
        private NsdManager nsd;
        private WifiManager.MulticastLock lock;
        private BluetoothLeAdvertiser adv;
        private final AdvertiseCallback advCb = new AdvertiseCallback() {
        };

        Finder() {
            t.start();
            h = new Handler(t.getLooper());
        }

        void open() {
            if (off) return;
            try {
                WifiManager w = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                lock = w.createMulticastLock("liuli-quickshare");
                lock.setReferenceCounted(false);
                lock.acquire();
            } catch (Exception ignored) {       // 沒有也多半找得到，只是有些機器會濾掉群播
            }
            try {
                nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
                nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, this);
            } catch (Exception ignored) {
            }
            beacon();
        }

        /** 發不出去就算了，mDNS 照找。 */
        private void beacon() {
            adv = advertiser(ctx);
            if (adv == null) return;
            try {
                // 不可連線的廣播：不必帶 3 個位元組的旗標，內容才塞得進 31 個位元組
                adv.startAdvertising(new AdvertiseSettings.Builder()
                                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                                .setConnectable(false).setTimeout(0).build(),
                        new AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                                .addServiceData(BEACON, QuickShareCore.beacon()).build(), advCb);
            } catch (Exception ignored) {
            }
        }

        void close() {
            h.removeCallbacksAndMessages(null);
            try {
                if (adv != null) adv.stopAdvertising(advCb);
            } catch (Exception ignored) {
            }
            try {
                if (nsd != null) nsd.stopServiceDiscovery(this);
            } catch (Exception ignored) {
            }
            try {
                if (lock != null) lock.release();
            } catch (Exception ignored) {
            }
            t.quitSafely();
        }

        private void run(Runnable r) {
            if (!off) h.post(() -> {
                if (!off) r.run();
            });
        }

        @Override
        public void onServiceFound(NsdServiceInfo s) {
            run(() -> {
                if (!QuickShareCore.isQuickShare(s.getServiceName())) return;
                alive.add(s.getServiceName());
                tries.remove(s.getServiceName());
                queue.add(s);
                resolveNext();
            });
        }

        @Override
        public void onServiceLost(NsdServiceInfo s) {
            run(() -> {
                String id = s.getServiceName();
                alive.remove(id);
                Share.Peer p = peers.remove(id);
                if (p != null) ev.lost(p);
            });
        }

        private void resolveNext() {
            if (busy != null) return;
            do {
                if (queue.isEmpty()) return;
                busy = queue.poll();
            } while (!alive.contains(busy.getServiceName()) && (busy = null) == null);
            final NsdServiceInfo s = busy;
            // 有些機器查了就沒下文，不設時限後面的會全部卡住
            h.postDelayed(limit = () -> resolved(s, null), 8000);
            try {
                nsd.resolveService(s, new NsdManager.ResolveListener() {
                    @Override
                    public void onServiceResolved(NsdServiceInfo r) {
                        run(() -> resolved(s, r));
                    }

                    @Override
                    public void onResolveFailed(NsdServiceInfo x, int code) {
                        run(() -> resolved(s, null));
                    }
                });
            } catch (Exception e) {
                run(() -> resolved(s, null));
            }
        }

        /** @param r 查到的結果；null＝失敗或逾時，隔一下再試，最多三次。 */
        private void resolved(final NsdServiceInfo s, NsdServiceInfo r) {
            if (off || busy != s) return;       // 已經當成逾時處理過了
            busy = null;
            h.removeCallbacks(limit);
            String id = s.getServiceName();
            if (r != null) {
                if (alive.contains(id)) add(id, r);
            } else {
                Integer n = tries.get(id);
                tries.put(id, n = n == null ? 1 : n + 1);
                if (n < 3) h.postDelayed(() -> {
                    if (off) return;
                    queue.add(s);
                    resolveNext();
                }, 700);
            }
            resolveNext();
        }

        private void add(String id, NsdServiceInfo r) {
            InetAddress a = address(r);
            if (a == null || r.getPort() <= 0 || isMine(a)) return;
            byte[] n = r.getAttributes().get("n");
            QuickShareCore.Info i = n == null ? null
                    : QuickShareCore.parseInfo(QuickShareCore.unbase64(new String(n, QuickShareCore.UTF8)));
            // 沒開放給所有人的手機：沒有名稱，連過去也一定被擋，列出來只會讓人白按
            if (i != null && i.hidden) return;
            String label = i == null || i.name.isEmpty() ? "Android 手機" : i.name;
            String host = a.getHostAddress();
            // 手機重新開始接收會換一個代號，舊的要過一陣子才消失；同一個位址只留最新的
            for (Share.Peer o : peers.values().toArray(new Share.Peer[0]))
                if (!o.id.equals(id) && o.host.equals(host)) {
                    peers.remove(o.id);
                    ev.lost(o);
                }
            Share.Peer p = new Share.Peer(Share.QUICK, id, label, host, r.getPort(), "");
            peers.put(id, p);
            ev.found(p);
        }

        /** 有 IPv4 就用 IPv4：IPv6 的區域位址要連同網卡名稱才連得上，比較容易出錯。 */
        private InetAddress address(NsdServiceInfo r) {
            if (Build.VERSION.SDK_INT >= 34)
                for (InetAddress a : r.getHostAddresses()) if (a instanceof Inet4Address) return a;
            return r.getHost();
        }

        /** 電視自己也可能開著 Quick Share，不要列出自己。 */
        private boolean isMine(InetAddress a) {
            try {
                return NetworkInterface.getByInetAddress(a) != null;
            } catch (Exception e) {
                return false;
            }
        }

        @Override
        public void onDiscoveryStarted(String type) {
        }

        @Override
        public void onDiscoveryStopped(String type) {
        }

        /** 多半是 Wi-Fi 剛好還沒連上，過幾秒再找。 */
        @Override
        public void onStartDiscoveryFailed(String type, int code) {
            if (!off) h.postDelayed(() -> {
                if (off) return;
                try {
                    nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, this);
                } catch (Exception ignored) {
                }
            }, 5000);
        }

        @Override
        public void onStopDiscoveryFailed(String type, int code) {
        }
    }
}
