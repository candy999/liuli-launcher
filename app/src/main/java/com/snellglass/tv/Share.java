package com.snellglass.tv;

/**
 * 「送到手機」：把畫面上 QR code 的那個網址，直接送到同一個區網裡的手機。QR code 照樣留著，這是多一條路。
 *
 * 兩種送法各一個引擎，介面一樣：
 * <ul>
 * <li>{@link LocalSend}：手機要先裝 LocalSend 並開著（iPhone、Android 都可以）。</li>
 * <li>{@link QuickShare}：Android 手機內建的 Quick Share，接收範圍要設成「所有人」。</li>
 * </ul>
 * 引擎的回呼可能來自任何執行緒；畫面那邊自己上鎖、自己標記重畫。
 */
final class Share {
    static final int LOCALSEND = 0, QUICK = 1;

    /** 傳送狀態。 */
    static final int IDLE = 0;
    /** 正在連線。 */
    static final int CONNECTING = 1;
    /** 等對方在手機上按接受。info＝配對碼（Quick Share 的四位數，兩邊對一下）；沒有就是空字串。 */
    static final int WAITING = 2;
    /** 送到了。 */
    static final int DONE = 3;
    /** 對方按了拒絕。 */
    static final int REJECTED = 4;
    /** 失敗。info＝給使用者看的一句原因。 */
    static final int FAILED = 5;

    private Share() {
    }

    /** 找到的一支手機（或其他裝置）。 */
    static final class Peer {
        final int kind;
        /** 同一種引擎裡不會重複的代號（LocalSend 用指紋，Quick Share 用 mDNS 服務名稱）。 */
        final String id;
        final String name;
        /** 引擎自己用的東西：位址、埠號、憑證指紋等等。畫面不看。 */
        final String host;
        final int port;
        final String extra;

        Peer(int kind, String id, String name, String host, int port, String extra) {
            this.kind = kind;
            this.id = id;
            this.name = name == null || name.isEmpty() ? "未命名裝置" : name;
            this.host = host;
            this.port = port;
            this.extra = extra == null ? "" : extra;
        }
    }

    interface Events {
        /** 找到一支（同一個 id 再叫一次＝更新名稱或位址）。 */
        void found(Peer p);

        /** 不見了。 */
        void lost(Peer p);

        /** 傳送進度：state 是上面那幾個常數。 */
        void status(Peer p, int state, String info);
    }

    /** 兩個引擎共同的介面。start／stop 可以重複叫；send 不會卡住呼叫的執行緒。 */
    interface Engine {
        void start();

        void stop();

        /** [title]＝這個網址的標題（可以是空的）；手機的接收畫面有地方放的話就顯示它。 */
        void send(Peer p, String url, String title);
    }
}
