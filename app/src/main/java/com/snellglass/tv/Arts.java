package com.snellglass.tv;

import android.os.SystemClock;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;

/**
 * 藝文咖的資料，都是公開、不用金鑰的來源，由電視直接連：
 * 展覽與演出（文化部藝文活動開放資料）、節慶與地方活動（交通部觀光署活動資料）、院線票房（國家電影及視聽文化中心開放資料）。
 * 只留進行中和 45 天內開始的，照離設定的縣市遠近排；內容照原樣顯示，不改寫。
 * 有人在看藝文咖（或輪播有排到它、或開著藝文頁）才抓。
 */
final class Arts {
    static final int EXPO = 0, SHOW = 1, FEST = 2, FILM = 3, NEWS = 4;
    /** 分頁和資訊卡由左到右的順序：新聞每天有新的放最前面；票房是另一回事，放最後。 */
    static final int[] ORDER = {NEWS, EXPO, SHOW, FEST, FILM};

    static int posOf(int cat) {
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == cat) return i;
        return 0;
    }

    static final String[] CATS = {"展覽", "演出", "節慶活動", "院線票房", "藝文新聞"};
    static final String[] FROM = {"文化部藝文活動", "文化部藝文活動", "交通部觀光署", "國家電影及視聽文化中心", "中央社文化版、Openbook 閱讀誌"};
    /** 藝文新聞的來源：跟新聞一樣只讀公開的 RSS，照原樣顯示。 */
    private static final News.Src[] NEWS_SRC = {
            new News.Src("中央社", "台灣", "國家通訊社・政府出資", "https://feeds.feedburner.com/rsscna/culture", false),
            new News.Src("Openbook 閱讀誌", "台灣", "非營利書評媒體", "https://www.openbook.org.tw/rss.xml", false)};
    private static final long DAY = 86400_000L;

    static final class Item {
        int cat;
        String title = "", kind = "", place = "", city = "", price = "", text = "", link = "", img = "";
        /** 起訖（毫秒）；演出的 start 是下一場的開演時間。電影的 start 是上映日。 */
        long start, end;
        float lat, lon, km = -1f;
        /** 電影：累計票房（元）、累計人次、上映戲院數。 */
        long gross, tickets;
        int theaters;
    }

    /** 每一類排好的清單；null＝還沒抓到。 */
    final Item[][] lists = new Item[5][];
    final boolean[] tried = new boolean[5];
    volatile int seq;
    volatile long touched;
    volatile float lat = 25.04f, lon = 121.56f;
    volatile String cityName = "臺北市";

    /** 展覽、演出、節慶還沒排序、還沒濾掉過期的原始清單（存檔存的就是這份）。 */
    private final ArrayList<ArrayList<Item>> raw = new ArrayList<>(java.util.Arrays.asList((ArrayList<Item>) null, null, null));
    /** 每一類：上次抓成功的時刻（牆上時鐘，存檔裡帶著）、下次可以再試的時刻（開機後毫秒）、連續失敗幾次。 */
    private final long[] okAt = new long[5], next = new long[5];
    private final int[] fails = new int[5];
    private boolean loaded;
    private long sortedAt;
    private float sortedLat = Float.NaN;
    /** 活動資料一天抓一次就夠（來源自己也是一天更新一次），抓太勤會被擋。 */
    private static final long DAILY = 20 * 3600_000L;
    /** 抓不到：十分鐘、一小時、六小時後再試，不要每分鐘去敲。 */
    private static final long[] BACKOFF = {10 * 60_000L, 3600_000L, 6 * 3600_000L};
    private Thread thread;

    synchronized void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "arts");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private boolean due(int cat, long every) {
        return Math.abs(System.currentTimeMillis() - okAt[cat]) > every && SystemClock.elapsedRealtime() >= next[cat];
    }

    private void done(int cat, boolean ok) {
        if (ok) {
            okAt[cat] = System.currentTimeMillis();
            fails[cat] = 0;
        } else {
            next[cat] = SystemClock.elapsedRealtime() + BACKOFF[Math.min(fails[cat], BACKOFF.length - 1)];
            fails[cat]++;
        }
        tried[cat] = true;
        seq++;
    }

    private void resort() {
        for (int c = 0; c < 3; c++) if (raw.get(c) != null) lists[c] = sort(new ArrayList<>(raw.get(c)), c);
        sortedLat = lat;
        sortedAt = SystemClock.elapsedRealtime();
        seq++;
    }

    private void loop() {
        while (true) {
            try {
                Thread.sleep(1500);
                if (SystemClock.uptimeMillis() - touched > 5000) continue;
                long now = SystemClock.elapsedRealtime();
                if (!loaded) {                             // 開機先拿上次存的，不用等網路
                    loaded = true;
                    load();
                    resort();
                }
                // 換了縣市：距離重算、重排；每半小時也重排一次，把已經結束、已經開演的拿掉
                if (sortedLat != lat || now - sortedAt > 30 * 60_000L) resort();
                if (due(EXPO, DAILY)) {
                    boolean ok = false;
                    try {
                        raw.set(EXPO, culture(6, "展覽"));
                        lists[EXPO] = sort(new ArrayList<>(raw.get(EXPO)), EXPO);
                        ok = true;
                        save(EXPO);
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts expo " + e);
                    }
                    done(EXPO, ok);
                }
                if (due(SHOW, DAILY)) {
                    ArrayList<Item> all = new ArrayList<>();
                    int[] ids = {17, 1, 2, 3, 5, 4};
                    String[] kinds = {"演唱會", "音樂", "戲劇", "舞蹈", "獨立音樂", "親子"};
                    boolean ok = true;
                    for (int i = 0; i < ids.length; i++) {
                        Thread.sleep(1200);            // 同一台伺服器連抓幾份，中間隔一下
                        try {
                            all.addAll(culture(ids[i], kinds[i]));
                        } catch (Throwable e) {
                            ok = false;
                            android.util.Log.w("SnellGlass", "arts show " + ids[i] + " " + e);
                            if (i == 0) break;         // 第一份就不通：整台多半都不通，不要再敲另外五次
                        }
                    }
                    if (ok || !all.isEmpty()) {
                        raw.set(SHOW, all);
                        lists[SHOW] = sort(new ArrayList<>(all), SHOW);
                        if (ok) save(SHOW);
                    }
                    done(SHOW, ok);
                }
                if (due(FEST, DAILY)) {
                    boolean ok = false;
                    try {
                        raw.set(FEST, festivals());
                        lists[FEST] = sort(new ArrayList<>(raw.get(FEST)), FEST);
                        ok = true;
                        save(FEST);
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts fest " + e);
                    }
                    done(FEST, ok);
                }
                if (due(FILM, DAILY)) {
                    boolean ok = false;
                    try {
                        lists[FILM] = films();
                        ok = true;
                        save(FILM);
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts film " + e);
                    }
                    done(FILM, ok);
                }
                if (due(NEWS, 30 * 60_000L)) {
                    boolean ok = false;
                    try {
                        lists[NEWS] = artNews();
                        ok = true;
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts news " + e);
                    }
                    done(NEWS, ok);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "arts", e);
            }
        }
    }

    /** 藝文新聞：各來源最新的 15 則合在一起，新的排前面。全部抓不到就丟例外（留著舊的）。 */
    private static Item[] artNews() throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        Throwable err = null;
        for (News.Src s : NEWS_SRC) {
            try {
                for (News.Item n : News.parse(-1, s, News.get(s), 15)) {
                    Item it = new Item();
                    it.cat = NEWS;
                    it.title = (n.tag.isEmpty() ? "" : "【" + n.tag + "】") + n.title;
                    it.place = s.name;
                    it.kind = n.by;
                    it.text = n.text;
                    it.link = n.link;
                    it.img = n.img;
                    it.start = n.time;
                    out.add(it);
                }
            } catch (Throwable e) {
                err = e;
            }
        }
        if (out.isEmpty()) throw new Exception("no arts news: " + err);
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.start, a.start));
        return out.toArray(new Item[0]);
    }

    // ------------------------------------------------------------------ 存檔：arts<類>.json＝{"at":抓到的時刻,"items":[…]}

    private static final int FILE_V = 2;
    private static final String[] SF = {"title", "kind", "place", "city", "price", "text", "link", "img"};

    private void save(int cat) {
        java.io.File dir = Life.dir;
        if (dir == null) return;
        try {
            JSONArray a = new JSONArray();
            Iterable<Item> src = cat == FILM ? java.util.Arrays.asList(lists[FILM]) : raw.get(cat);
            for (Item it : src) {
                JSONObject o = new JSONObject();
                String[] v = {it.title, it.kind, it.place, it.city, it.price, it.text, it.link, it.img};
                for (int i = 0; i < SF.length; i++) if (!v[i].isEmpty()) o.put(SF[i], v[i]);
                o.put("start", it.start).put("end", it.end);
                if (it.lat != 0f) o.put("lat", it.lat).put("lon", it.lon);
                if (cat == FILM) o.put("gross", it.gross).put("tickets", it.tickets).put("theaters", it.theaters);
                a.put(o);
            }
            java.io.File tmp = new java.io.File(dir, "arts" + cat + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(new JSONObject().put("v", FILE_V).put("at", System.currentTimeMillis()).put("items", a).toString().getBytes("UTF-8"));
            }
            tmp.renameTo(new java.io.File(dir, "arts" + cat + ".json"));
        } catch (Throwable e) {
            android.util.Log.w("SnellGlass", "arts save " + cat + " " + e);
        }
    }

    private void load() {
        java.io.File dir = Life.dir;
        if (dir == null) return;
        for (int cat = 0; cat <= FILM; cat++) {
            java.io.File f = new java.io.File(dir, "arts" + cat + ".json");
            if (!f.exists()) continue;
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                int n = 0, k;
                while (n < buf.length && (k = in.read(buf, n, buf.length - n)) > 0) n += k;
                JSONObject root = new JSONObject(new String(buf, 0, n, "UTF-8"));
                if (root.optInt("v") != FILE_V) continue;      // 舊格式、或上一版抓得不完整的：當作沒有，重抓
                JSONArray a = root.getJSONArray("items");
                ArrayList<Item> out = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Item it = new Item();
                    it.cat = cat;
                    it.title = o.optString("title");
                    it.kind = o.optString("kind");
                    it.place = o.optString("place");
                    it.city = o.optString("city");
                    it.price = o.optString("price");
                    it.text = o.optString("text");
                    it.link = o.optString("link");
                    it.img = o.optString("img");
                    it.start = o.optLong("start");
                    it.end = o.optLong("end");
                    it.lat = (float) o.optDouble("lat", 0.0);
                    it.lon = (float) o.optDouble("lon", 0.0);
                    it.gross = o.optLong("gross");
                    it.tickets = o.optLong("tickets");
                    it.theaters = o.optInt("theaters");
                    out.add(it);
                }
                if (cat == FILM) lists[FILM] = out.toArray(new Item[0]);
                else raw.set(cat, out);
                okAt[cat] = root.optLong("at");
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "arts load " + cat + " " + e);
            }
        }
    }

    // ------------------------------------------------------------------ 共用

    static long today() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 「2026/12/10」「2026/12/10 19:30:00」「2026-12-10T19:30:00+08:00」→ 毫秒（當地時間）；看不懂回 0。 */
    static long time(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})(?:[ T](\\d{1,2}):(\\d{2}))?").matcher(s);
        if (!m.find()) return 0;
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)), m.group(4) == null ? 0 : Integer.parseInt(m.group(4)),
                m.group(5) == null ? 0 : Integer.parseInt(m.group(5)));
        return c.getTimeInMillis();
    }

    private static double num(String s) {
        try {
            return s == null || s.isEmpty() ? 0.0 : Double.parseDouble(s.trim());
        } catch (Throwable e) {
            return 0.0;
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replaceAll("[\\t\\x0B\\f\\r ]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{2,}", "\n").trim();
    }

    /** 地址開頭的縣市（「台」一律寫成「臺」，去掉前面的郵遞區號）；看不出來回 ""。 */
    static String cityOf(String addr) {
        if (addr == null) return "";
        String a = addr.replaceAll("^[\\d\\s-]+", "").replace('台', '臺');
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(..[市縣])").matcher(a);
        return m.find() ? m.group(1) : "";
    }

    private float km(float la, float lo) {
        if (la < 20f || la > 27f || lo < 117f || lo > 123f) return -1f;
        double dy = (la - lat) * 111.0, dx = (lo - lon) * 111.0 * Math.cos(Math.toRadians(lat));
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /**
     * 全臺的都留著，已經結束（演出是已經開演）的拿掉。
     * 展覽：正在展的排前面、還沒開展的在後面，各自由近到遠——假日開車去看，不限本地。
     * 演出和活動有日期：先分 40 公里內、120 公里內、其他三圈，同一圈裡看誰先開始。
     */
    private Item[] sort(ArrayList<Item> in, final int cat) {
        final String home = cityName;
        final long t0 = today(), now = System.currentTimeMillis();
        for (java.util.Iterator<Item> i = in.iterator(); i.hasNext(); ) {
            Item it = i.next();
            if ((it.end > 0 && it.end < t0) || (cat == SHOW && it.start < now - 20 * 60_000L)) i.remove();
            else {
                it.km = it.lat != 0f ? km(it.lat, it.lon) : -1f;
                // 來源的座標有的是錯的（同名的館定位到別的縣市）：跟地址寫的縣市差太遠就不採用
                int ci = cityIndex(it.city);
                if (it.km >= 0f && ci >= 0 && dist(it.lat, it.lon, Weather.LAT[ci], Weather.LON[ci]) > (BIG.contains(it.city) ? 110f : 60f)) it.km = -1f;
            }
        }
        Collections.sort(in, (a, b) -> {
            if (cat == EXPO) {
                boolean oa = a.start <= now, ob = b.start <= now;
                if (oa != ob) return oa ? -1 : 1;
                float ka = far(a, home), kb = far(b, home);
                if (ka != kb) return Float.compare(ka, kb);
                return a.end != b.end ? Long.compare(a.end, b.end) : a.title.compareTo(b.title);
            }
            int ra = ring(a, home), rb = ring(b, home);
            if (ra != rb) return ra - rb;
            long ka = Math.max(a.start, t0), kb = Math.max(b.start, t0);
            return ka != kb ? Long.compare(ka, kb) : a.title.compareTo(b.title);
        });
        return in.subList(0, Math.min(in.size(), 400)).toArray(new Item[0]);
    }

    /** 縣市中心到最遠的鄉鎮超過 60 公里的那幾個。 */
    private static final String BIG = "花蓮縣臺東縣南投縣高雄市屏東縣臺中市新北市宜蘭縣嘉義縣";

    private static int cityIndex(String city) {
        for (int i = 0; i < Weather.NAMES.length; i++) if (Weather.NAMES[i].equals(city)) return i;
        return -1;
    }

    private static float dist(float la, float lo, float la2, float lo2) {
        double dy = (la - la2) * 111.0, dx = (lo - lo2) * 111.0 * Math.cos(Math.toRadians(la2));
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** 排序用的距離：沒有可信座標的，用地址寫的縣市的中心點；連縣市都看不出來的排最後。 */
    private float far(Item a, String home) {
        if (a.km >= 0f) return a.km;
        if (a.city.equals(home)) return 20f;
        int ci = cityIndex(a.city);
        return ci < 0 ? 9999f : Math.max(40f, dist(Weather.LAT[ci], Weather.LON[ci], lat, lon));
    }

    private int ring(Item a, String home) {
        float k = far(a, home);
        return k < 40f ? 0 : k < 120f ? 1 : 2;
    }

    // ------------------------------------------------------------------ 文化部：展覽、演出

    /**
     * 文化部 iCulture（2026 年底改版後的介面；舊的 SearchShowAction.do 已經下線）。一頁 60 筆、邊讀邊挑：
     * 有的展覽一檔就列了三千多個場次，整份讀進記憶體會有幾 MB。
     */
    private ArrayList<Item> culture(int category, String kind) throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        final int SIZE = 60;
        // 參數叫 page，實際上是「從第幾筆開始」（page=1 會從第二筆給起），所以一次跳 SIZE
        for (int page = 0; page < 12 * SIZE; page += SIZE) {
            if (page > 0) Thread.sleep(1200);
            HttpURLConnection c = Net.open("https://cloud.culture.tw/data/api/frontsite/inquiry/event?page=" + page + "&size=" + SIZE + "&sort=id,desc&category=" + category + "&onSale=0");
            int rows = 0;
            boolean sawRows = false;
            try (JsonReader r = stream(c)) {
                r.beginObject();
                while (r.hasNext()) {
                    if (r.nextName().equals("rows") && r.peek() == JsonToken.BEGIN_ARRAY) {
                        sawRows = true;
                        r.beginArray();
                        while (r.hasNext()) {
                            rows++;
                            Item it = row(r, category == 6, kind);
                            if (it != null && seen.add(it.title + "|" + it.place)) out.add(it);
                        }
                        r.endArray();
                    } else r.skipValue();
                }
                r.endObject();
            } finally {
                c.disconnect();
            }
            if (!sawRows) throw new Exception("culture " + category + ": no rows");
            if (rows < SIZE) break;
        }
        return out;
    }

    private static Item row(JsonReader r, boolean expo, String kind) throws Exception {
        long t0 = today(), now = System.currentTimeMillis(), horizon = t0 + 45 * DAY;
        String title = "", text = "", web = "", promo = "", img = "";
        long start = 0, end = 0, at = 0;
        boolean picked = false, onSale = false;
        String place = "", addr = "", price = "", la = "", lo = "";
        r.beginObject();
        while (r.hasNext()) {
            String n = r.nextName();
            if (n.equals("title")) title = clean(str(r));
            else if (n.equals("startDate")) start = time(str(r));
            else if (n.equals("endDate")) end = time(str(r));
            else if (n.equals("descriptionFilterHtml")) text = clean(str(r));
            else if (n.equals("webSales")) web = str(r).trim();
            else if (n.equals("sourceWebPromote")) promo = str(r).trim();
            else if (n.equals("imageUrl")) img = str(r).trim();
            else if (n.equals("showInfoList") && r.peek() == JsonToken.BEGIN_ARRAY) {
                r.beginArray();
                while (r.hasNext()) {
                    long t = 0;
                    String p = "", a = "", pr = "", y = "", x = "", sale = "";
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        if (k.equals("time")) t = time(str(r));
                        else if (k.equals("locationName")) p = str(r);
                        else if (k.equals("location")) a = str(r);
                        else if (k.equals("price")) pr = str(r);
                        else if (k.equals("latitude")) y = str(r);
                        else if (k.equals("longitude")) x = str(r);
                        else if (k.equals("onSales")) sale = str(r);
                        else r.skipValue();
                    }
                    r.endObject();
                    // 展覽拿第一個場次；演出拿還沒演的那幾場裡最早的一場
                    if (!picked || (!expo && t >= now - 20 * 60_000L && (at < now - 20 * 60_000L || t < at))) {
                        picked = true;
                        at = t;
                        place = p;
                        addr = a;
                        price = pr;
                        la = y;
                        lo = x;
                        onSale = "Y".equalsIgnoreCase(sale);
                    }
                }
                r.endArray();
            } else r.skipValue();
        }
        r.endObject();
        if (title.isEmpty() || start == 0 || end < t0 || start > horizon || !picked) return null;
        if (!expo && (at < now - 20 * 60_000L || at > horizon)) return null;
        Item it = new Item();
        it.cat = expo ? EXPO : SHOW;
        it.kind = kind;
        it.title = title;
        it.start = expo ? start : at;
        it.end = expo ? end : Math.max(end, at);
        it.place = clean(place);
        addr = clean(addr);
        it.city = cityOf(addr);
        if (it.place.isEmpty()) it.place = addr;
        it.price = price(price, onSale);
        it.lat = (float) num(la);
        it.lon = (float) num(lo);
        it.text = text.length() > 1200 ? text.substring(0, 1200) + "…" : text;
        it.link = web.startsWith("http") ? web : promo.startsWith("http") ? promo : "";
        it.img = img.startsWith("http") ? img : img.startsWith("/") ? "https://cloud.culture.tw" + img : "";
        return it;
    }

    /** 各單位的票價寫法不一：「3000、2800」「全票+50;團體票+30」「/+150」。整理成一行；空的＝沒寫。 */
    static String price(String raw, boolean onSale) {
        String p = clean(raw).replace('\n', ' ').replaceAll("^[/、;,+\\s]+", "").replace("+", " ").replaceAll("\\s*[;；]\\s*", "、").replaceAll("\\s+", " ").trim();
        if (p.matches("[\\d、,，\\s]+")) p = p.replace("，", "、").replace(",", "、").replaceAll("\\s+", "") + " 元";
        if (p.equals("0 元") || p.equals("0")) p = "免費";
        return p.length() > 60 ? p.substring(0, 60) + "…" : p;
    }

    // ------------------------------------------------------------------ 觀光署：節慶、地方活動（檔案 2.5 MB，邊讀邊挑）

    private static JsonReader stream(HttpURLConnection c) throws Exception {
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        InputStream in = c.getInputStream();
        PushbackReader r = new PushbackReader(new InputStreamReader(new java.io.BufferedInputStream(in, 32768), "UTF-8"), 1);
        int ch = r.read();
        if (ch != 0xFEFF && ch >= 0) r.unread(ch);                // 開頭的 BOM
        return new JsonReader(r);
    }

    private static String str(JsonReader r) throws Exception {
        if (r.peek() == JsonToken.NULL) {
            r.nextNull();
            return "";
        }
        if (r.peek() == JsonToken.STRING || r.peek() == JsonToken.NUMBER) return r.nextString();
        r.skipValue();
        return "";
    }

    private ArrayList<Item> festivals() throws Exception {
        HttpURLConnection c = Net.open("https://media.taiwan.net.tw/XMLReleaseALL_public/v2.0/Zh_tw/EventList.json");
        ArrayList<Item> out = new ArrayList<>();
        long t0 = today(), horizon = t0 + 45 * DAY;
        try (JsonReader r = stream(c)) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"Events".equals(r.nextName())) {
                    r.skipValue();
                    continue;
                }
                r.beginArray();
                while (r.hasNext()) {
                    Item it = new Item();
                    it.cat = FEST;
                    it.kind = "活動";
                    String town = "", street = "";
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        switch (k) {
                            case "EventName": it.title = clean(str(r)); break;
                            case "Description": it.text = clean(str(r)); break;
                            case "PositionLat": it.lat = (float) num(str(r)); break;
                            case "PositionLon": it.lon = (float) num(str(r)); break;
                            case "WebsiteURL": it.link = str(r).trim(); break;
                            case "FeeInfo": it.price = clean(str(r)).replace('\n', ' '); break;
                            case "StartDateTime": it.start = time(str(r)); break;
                            case "EndDateTime": it.end = time(str(r)); break;
                            case "PostalAddress":
                                if (r.peek() != JsonToken.BEGIN_OBJECT) {
                                    r.skipValue();
                                    break;
                                }
                                r.beginObject();
                                while (r.hasNext()) {
                                    String a = r.nextName();
                                    if ("City".equals(a)) it.city = str(r).replace('台', '臺');
                                    else if ("Town".equals(a)) town = str(r);
                                    else if ("StreetAddress".equals(a)) street = str(r);
                                    else r.skipValue();
                                }
                                r.endObject();
                                break;
                            case "Images":
                                if (r.peek() != JsonToken.BEGIN_ARRAY) {
                                    r.skipValue();
                                    break;
                                }
                                r.beginArray();
                                while (r.hasNext()) {
                                    if (r.peek() != JsonToken.BEGIN_OBJECT) {
                                        r.skipValue();
                                        continue;
                                    }
                                    r.beginObject();
                                    while (r.hasNext()) {
                                        if ("URL".equals(r.nextName()) && it.img.isEmpty()) it.img = str(r).trim();
                                        else r.skipValue();
                                    }
                                    r.endObject();
                                }
                                r.endArray();
                                break;
                            default: r.skipValue();
                        }
                    }
                    r.endObject();
                    if (it.title.isEmpty() || it.start == 0 || it.end < t0 || it.start > horizon) continue;
                    if (it.text.length() > 1200) it.text = it.text.substring(0, 1200) + "…";
                    if (it.img.contains("not-found") || !it.img.startsWith("http")) it.img = "";
                    if (!it.link.startsWith("http")) it.link = "";
                    it.place = (it.city + town + (street.length() <= 24 ? street : "")).trim();
                    if (it.price.length() > 60) it.price = it.price.substring(0, 60) + "…";
                    out.add(it);
                }
                r.endArray();
            }
        } finally {
            c.disconnect();
        }
        return out;
    }

    // ------------------------------------------------------------------ 票房：近兩個月上映的片，照累計票房排

    private Item[] films() throws Exception {
        HttpURLConnection c = Net.open("https://boxofficetw.tfai.org.tw/OpenData/statistic/since2016");
        ArrayList<Item> out = new ArrayList<>();
        long since = today() - 60 * DAY;
        try (JsonReader r = stream(c)) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"List".equals(r.nextName())) {
                    r.skipValue();
                    continue;
                }
                r.beginArray();
                while (r.hasNext()) {
                    Item it = new Item();
                    it.cat = FILM;
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        switch (k) {
                            case "Name": it.title = str(r).trim(); break;
                            case "Country": it.kind = str(r).trim(); break;
                            case "Issue": it.place = str(r).replace("##", "、").trim(); break;
                            case "ReleaseDate": it.start = time(str(r)); break;
                            case "TheaterCount": it.theaters = (int) num(str(r)); break;
                            case "TotalTickets": it.tickets = (long) num(str(r)); break;
                            case "TotalAmounts": it.gross = (long) num(str(r)); break;
                            default: r.skipValue();
                        }
                    }
                    r.endObject();
                    if (it.title.isEmpty() || it.start < since || it.gross <= 0) continue;
                    if ("中華民國".equals(it.kind)) it.kind = "臺灣";
                    it.link = "https://boxofficetw.tfai.org.tw/";
                    out.add(it);
                }
                r.endArray();
            }
        } finally {
            c.disconnect();
        }
        if (out.isEmpty()) throw new IllegalStateException("no films");
        Collections.sort(out, (a, b) -> Long.compare(b.gross, a.gross));
        return out.subList(0, Math.min(out.size(), 30)).toArray(new Item[0]);
    }

    // ------------------------------------------------------------------ 畫面共用的寫法

    private static String md(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return (c.get(Calendar.MONTH) + 1) + "/" + c.get(Calendar.DAY_OF_MONTH);
    }

    private static final String[] WEEK = {"日", "一", "二", "三", "四", "五", "六"};

    /** 短的時間說明：展覽「剩 12 天」、演出「12/13（日）19:30」、活動「進行中・到 12/31」。 */
    static String when(Item it) {
        long t0 = today();
        if (it.cat == NEWS) {                              // 今天的寫幾點，之前的寫日期
            if (it.start <= 0) return "";
            if (it.start < t0) return md(it.start);
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(it.start);
            int m = c.get(Calendar.MINUTE);
            return c.get(Calendar.HOUR_OF_DAY) + ":" + (m < 10 ? "0" : "") + m;
        }
        if (it.cat == FILM) return md(it.start) + " 上映";
        if (it.cat == SHOW) {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(it.start);
            long days = (it.start - t0) / DAY;
            String d = days == 0 ? "今天" : days == 1 ? "明天" : md(it.start) + "（" + WEEK[c.get(Calendar.DAY_OF_WEEK) - 1] + "）";
            int h = c.get(Calendar.HOUR_OF_DAY), m = c.get(Calendar.MINUTE);
            return h == 0 && m == 0 ? d : d + " " + h + ":" + (m < 10 ? "0" : "") + m;
        }
        if (it.start > t0) {
            long days = (it.start - t0) / DAY;
            return (days == 1 ? "明天" : days + " 天後") + "開始";
        }
        long left = (it.end - t0) / DAY;
        return left <= 0 ? "今天最後一天" : left <= 60 ? "剩 " + left + " 天" : "到 " + md(it.end);
    }

    /** 完整的期間：「12/10 – 12/31」或單日「12/13（日）19:30」。 */
    static String span(Item it) {
        if (it.cat == SHOW || it.cat == FILM || it.cat == NEWS) return when(it);
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance(), n = Calendar.getInstance();
        a.setTimeInMillis(it.start);
        b.setTimeInMillis(it.end);
        String ya = a.get(Calendar.YEAR) != n.get(Calendar.YEAR) ? a.get(Calendar.YEAR) + "/" : "", yb = b.get(Calendar.YEAR) != n.get(Calendar.YEAR) ? b.get(Calendar.YEAR) + "/" : "";
        return it.end - it.start < DAY ? ya + md(it.start) : ya + md(it.start) + " – " + yb + md(it.end);
    }

    /** 票房金額：「1.23 億」「4,567 萬」。 */
    static String money(long v) {
        return v >= 100_000_000L ? String.format(java.util.Locale.US, "%.2f 億", v / 1e8) : String.format(java.util.Locale.US, "%,d 萬", v / 10_000L);
    }
}
