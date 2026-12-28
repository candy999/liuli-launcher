package com.snellglass.tv;

import com.nlf.calendar.JieQi;
import com.nlf.calendar.Lunar;
import com.nlf.calendar.LunarMonth;
import com.nlf.calendar.LunarTime;
import com.nlf.calendar.Solar;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;

/**
 * 農民曆：農曆日期、節氣、宜忌、沖煞、吉時、節日。曆法由 lunar 函式庫算（輸出簡體字，這裡用小對照表轉成正體）。
 * 一個 Almanac 是「某個國曆日」的資料；主畫面用 [now]：農曆的一天從 23:00（子時）起算，國曆節日照國曆。
 */
final class Almanac {
    int y, m, d;             // 國曆
    String year = "";        // 丙午年
    String zodiac = "";      // 馬
    String month = "";       // 十月 / 閏六月
    String dayText = "";     // 廿九
    String date = "";        // 十月廿九
    int lunarMonth, day;     // 農曆月（閏月為負）、日
    boolean monthEnd;
    String term;             // 這一天是節氣才有
    String nextTerm = "";    // 冬至　12月22日
    final List<String> yiList = new ArrayList<>(), jiList = new ArrayList<>(), fests = new ArrayList<>();
    String chong = "", hours = "";
    String festival;         // 節日（好幾個用・隔開），沒有是 null
    // 主畫面用
    String tag;              // 金色標籤：今天的節日／初一十五／節氣，都沒有就看明天
    String shichen = "";     // 現在的時辰
    // 以下是台灣紙本農民曆常見的欄位（規則與驗證見 docs/農民曆研究筆記.md）
    String gz = "";          // 日干支
    String jian = "", xiu = "", naYin = "", star = "";   // 建除、廿八宿、納音、九星
    String tai = "", pengZu = "", pos = "";              // 胎神、彭祖百忌、喜財福神方位
    String warn;             // 整天的警示（月破、受死…），沒有是 null
    final List<String> marks = new ArrayList<>();        // 小標記：天赦、月德、刀砧、勿探病…
    final List<String> gods = new ArrayList<>();         // 這一天的神明誕辰（全台普遍的排前面）
    String godCell;          // 月曆格子用的短名（全台普遍的才有）
    String godTag;           // 主畫面標籤用的全名

    boolean baiBai() {
        return day == 1 || day == 15;
    }

    boolean zuoYa() {
        return day == 2 || day == 16;
    }

    /** 月曆格子的小字：節日 > 節氣 > 初一顯示月份 > 農曆日。 */
    String cell() {
        if (!fests.isEmpty()) return fests.get(0);
        if (term != null) return term;
        if (godCell != null) return godCell;
        return day == 1 ? month : dayText;
    }

    boolean cellGold() {
        return !fests.isEmpty() || term != null || godCell != null;
    }

    static String head(List<String> l, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size() && i < n; i++) sb.append(i > 0 ? "・" : "").append(l.get(i));
        return sb.length() == 0 ? "—" : sb.toString();
    }

    static String shiChen(int hour) {
        return "子丑寅卯辰巳午未申酉戌亥".charAt(((hour + 1) / 2) % 12) + "時";
    }

    private static final HashMap<Integer, Almanac> cache = new HashMap<>();

    /** 只看算過的；還沒算就回 null（不等正在算的那一天）。 */
    static Almanac peek(int y, int m, int d) {
        Almanac a = done.get(y * 500 + m * 32 + d);
        return a != null ? a : lite.get(y * 500 + m * 32 + d);
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, Almanac> lite = new java.util.concurrent.ConcurrentHashMap<>();

    /** 月曆格子用：只算農曆日、節氣、節日；宜忌、沖煞、吉時、下個節氣不算（那些佔掉大半時間，只有選中的那一天要）。 */
    static synchronized Almanac light(int y, int m, int d) {
        int key = y * 500 + m * 32 + d;
        Almanac a = done.get(key);
        if (a == null) a = lite.get(key);
        if (a != null) return a;
        if (lite.size() > 800) lite.clear();
        a = build(y, m, d, false);
        lite.put(key, a);
        return a;
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, Almanac> done = new java.util.concurrent.ConcurrentHashMap<>();

    /** 某個國曆日的農民曆（整天，不管子時換日）。算過的留著。 */
    static synchronized Almanac day(int y, int m, int d) {
        int key = y * 500 + m * 32 + d;
        Almanac a = cache.get(key);
        if (a != null) return a;
        if (cache.size() > 400) {
            cache.clear();
            done.clear();
        }
        a = build(y, m, d, true);
        cache.put(key, a);
        done.put(key, a);
        return a;
    }

    private static Almanac build(int y, int m, int d, boolean full) {
        Almanac a = new Almanac();
        a.y = y;
        a.m = m;
        a.d = d;
        try {
            Lunar lu = Solar.fromYmd(y, m, d).getLunar();
            a.day = lu.getDay();
            a.lunarMonth = lu.getMonth();
            a.year = lu.getYearInGanZhi() + "年";
            a.zodiac = hant(lu.getYearShengXiao());
            a.month = hant(lu.getMonthInChinese()) + "月";
            a.dayText = hant(lu.getDayInChinese());
            a.date = a.month + a.dayText;
            String jq = lu.getJieQi();
            a.term = jq == null || jq.isEmpty() ? null : hant(jq);
            a.gz = lu.getDayInGanZhi();
            a.jian = hant(lu.getZhiXing());
            a.xiu = hant(lu.getXiu());
            rules(a, y, m, d, lu);
            if (a.lunarMonth > 0) for (String[] g : Gods.on(a.lunarMonth, a.day)) {       // 閏月不算
                a.gods.add(g[0]);
                if (a.godCell == null && !g[1].isEmpty()) {
                    a.godCell = g[1];
                    a.godTag = g[0];
                }
            }
            Calendar t = Calendar.getInstance();
            if (full) {
            // 下一個節氣：從明天算起（今天就是節氣時不要再報今天）
            t.clear();
            t.set(y, m - 1, d);
            t.add(Calendar.DAY_OF_MONTH, 1);
            JieQi nj = Solar.fromYmd(t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, t.get(Calendar.DAY_OF_MONTH)).getLunar().getNextJieQi(true);
            Solar ns = nj.getSolar();
            a.nextTerm = hant(nj.getName()) + "　" + ns.getMonth() + "月" + ns.getDay() + "日";
            for (String s : lu.getDayYi()) addTerm(a.yiList, hant(s));
            for (String s : lu.getDayJi()) addTerm(a.jiList, hant(s));
            // 沖的歲數：被沖的那個干支出生的人今年幾歲（虛歲，年照農曆年算，跟紙本一樣）
            int age = ((gzIndex(lu.getYearInGanZhi()) - gzIndex(lu.getDayChongGan() + lu.getDayChong())) % 60 + 60) % 60 + 1;
            a.chong = "沖" + hant(lu.getDayChongShengXiao()) + " " + age + " 歲　煞" + hant(lu.getDaySha());
            a.naYin = hant(lu.getDayNaYin());
            a.star = hant(lu.getDayNineStar().getNumber() + lu.getDayNineStar().getColor());
            a.tai = hant(lu.getDayPositionTai()).replace(" ", "・");
            a.pengZu = head4(hant(lu.getPengZuGan())) + "・" + head4(hant(lu.getPengZuZhi()));
            a.pos = "喜" + hant(lu.getDayPositionXiDesc()) + "　財" + hant(lu.getDayPositionCaiDesc()) + "　福" + hant(lu.getDayPositionFuDesc());
            // 小標記裡要查函式庫吉神、廿八宿的那幾個
            String gan = a.gz.substring(0, 1), yg = lu.getYearGanByLiChun();
            int yi = GAN.indexOf(yg), season = season(ZHI.indexOf(lu.getMonthInGanZhiExact().substring(1)));
            for (String s : lu.getDayJiShen()) if ("月德".equals(s) || "月德合".equals(s) || "天德".equals(s) || "天德合".equals(s)) a.marks.add(s);
            if (yi >= 0 && SUI_DE.substring(yi, yi + 1).equals(gan)) a.marks.add("歲德");
            if (yi >= 0 && SUI_DE_HE.substring(yi, yi + 1).equals(gan)) a.marks.add("歲德合");
            if (a.xiu.equals("危昴胃畢".substring(season, season + 1))) a.marks.add("鳳凰日");
            if (a.xiu.equals("井尾牛壁".substring(season, season + 1))) a.marks.add("麒麟日");
            StringBuilder h = new StringBuilder();
            List<LunarTime> ts = lu.getTimes();
            for (int i = 0; i < ts.size() && i < 12; i++) {
                if ("吉".equals(ts.get(i).getTianShenLuck())) h.append(h.length() > 0 ? "　" : "").append(ts.get(i).getZhi());
            }
            a.hours = h.length() == 0 ? "—" : h.toString();
            }
            int lm = a.lunarMonth, ld = a.day;
            LunarMonth mm = LunarMonth.fromYm(lu.getYear(), lm);
            a.monthEnd = mm != null && ld == mm.getDayCount();
            // 國曆節日
            add(a, m == 1 && d == 1, "元旦");
            add(a, m == 2 && d == 14, "西洋情人節");
            add(a, m == 2 && d == 28, "和平紀念日");
            add(a, m == 3 && d == 8, "婦女節");
            add(a, m == 3 && d == 12, "植樹節");
            add(a, m == 4 && d == 4, "兒童節");
            add(a, m == 5 && d == 1, "勞動節");
            t.clear();
            t.set(y, m - 1, d);
            add(a, m == 5 && t.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY && d >= 8 && d <= 14, "母親節");
            add(a, m == 8 && d == 8, "父親節");
            add(a, m == 9 && d == 28, "教師節");
            add(a, m == 10 && d == 10, "國慶日");
            add(a, m == 10 && d == 25, "臺灣光復節");
            add(a, m == 10 && d == 31, "萬聖節");
            add(a, m == 12 && d == 24, "平安夜");
            add(a, m == 12 && d == 25, "聖誕節");
            add(a, m == 12 && d == 31, "跨年夜");
            // 農曆節日（閏月不算）
            add(a, lm == 1 && ld == 1, "春節");
            add(a, lm == 1 && ld == 2, "回娘家");
            add(a, lm == 1 && ld == 9, "天公生");
            add(a, lm == 1 && ld == 15, "元宵節");
            add(a, lm == 2 && ld == 2, "土地公生");
            add(a, lm == 3 && ld == 23, "媽祖生");
            add(a, lm == 5 && ld == 5, "端午節");
            add(a, lm == 7 && ld == 1, "開鬼門");
            add(a, lm == 7 && ld == 7, "七夕");
            add(a, lm == 7 && ld == 15, "中元節");
            add(a, lm == 7 && a.monthEnd, "關鬼門");
            add(a, lm == 8 && ld == 15, "中秋節");
            add(a, lm == 9 && ld == 9, "重陽節");
            add(a, lm == 12 && ld == 8, "臘八");
            add(a, lm == 12 && ld == 16, "尾牙");
            add(a, lm == 12 && ld == 24, "送神");
            add(a, lm == 12 && a.monthEnd, "除夕");
            add(a, "清明".equals(a.term), "清明節");
            if ("冬至".equals(a.term) || "立春".equals(a.term)) a.fests.add(a.term);
            if (!a.fests.isEmpty()) a.festival = join(a.fests, "・");
        } catch (Throwable ignored) {
        }
        return a;
    }

    // ---- 台灣紙本的規則（月份、季節一律照節氣）
    private static final String GAN = "甲乙丙丁戊己庚辛壬癸", ZHI = "子丑寅卯辰巳午未申酉戌亥";
    private static final String SHOU_SI = "卯酉戌辰亥巳子午丑未寅申";       // 受死：子月卯、丑月酉、寅月戌…
    private static final String CHONG_SANG = "癸己甲乙戊丙丁己庚辛戊壬";    // 重喪：子月癸、丑月己、寅月甲…
    private static final String[] SI_FEI = {"庚申辛酉", "壬子癸亥", "甲寅乙卯", "丙午丁巳"};     // 正四廢：春夏秋冬
    private static final String SUI_DE = "甲庚丙壬戊甲庚丙壬戊", SUI_DE_HE = "己乙辛丁癸己乙辛丁癸";

    private static int season(int monthZhi) {       // 寅卯辰＝0（春）…亥子丑＝3（冬）
        return ((monthZhi + 10) % 12) / 3;
    }

    private static int gzIndex(String gz) {
        int g = GAN.indexOf(gz.charAt(0)), z = ZHI.indexOf(gz.charAt(1));
        for (int i = 0; i < 60; i++) if (i % 10 == g && i % 12 == z) return i;
        return 0;
    }

    private static String head4(String s) {
        return s.length() > 4 ? s.substring(0, 4) : s;
    }

    /**
     * 某個月支之下，這一天整天的警示；沒有回 null。li、jue＝隔天是不是二分二至、四立。
     * 月破蓋過其他；正紅紗或「受死又逢四絕」寫諸事不宜；其餘看有沒有碰到重喪、重日、三喪或收開平日。
     */
    static String warnOf(int mz, String gz, boolean li, boolean jue) {
        int g = GAN.indexOf(gz.charAt(0)), z = ZHI.indexOf(gz.charAt(1)), sea = season(mz), jc = (z - mz + 12) % 12;
        boolean hong = mz % 3 == 1 && z == 1;                    // 辰未戌丑月的丑日
        if (z == (mz + 6) % 12) return hong ? "月破・正紅紗・諸事不宜" : "月破日・諸事不宜";
        boolean si = SHOU_SI.charAt(mz) == ZHI.charAt(z), fei = SI_FEI[sea].contains(gz);
        if (!si && !fei && !hong && !li && !jue) return null;
        StringBuilder sb = new StringBuilder();
        if (si) sb.append("受死日・");
        if (fei) sb.append("正四廢・");
        if (hong) sb.append("正紅紗・");
        if (li) sb.append("四離日・");
        if (jue) sb.append("四絕日・");
        boolean heavy = CHONG_SANG.charAt(mz) == GAN.charAt(g) || z == 5 || z == 11 || "辰未戌丑".charAt(sea) == ZHI.charAt(z)
                || ((si || li) && (jc == 3 || jc == 9 || jc == 10));
        return sb + (hong || (si && jue) ? "諸事不宜" : heavy ? "吉喜喪事均不取" : "吉喜事不取");
    }

    /** 警示與不必查函式庫吉神的小標記（月曆格子也要，所以要省）。交節當天照時刻切成節前、節後，兩段各算。 */
    private static void rules(Almanac a, int y, int m, int d, Lunar lu) {
        int mz0 = ZHI.indexOf(lu.getMonthInGanZhiExact().substring(1));
        int mz1 = a.term == null ? mz0 : ZHI.indexOf(Solar.fromYmdHms(y, m, d, 23, 59, 59).getLunar().getMonthInGanZhiExact().substring(1));
        Calendar t = Calendar.getInstance();
        t.clear();
        t.set(y, m - 1, d);
        t.add(Calendar.DAY_OF_MONTH, 1);
        String nj = Solar.fromYmd(t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, t.get(Calendar.DAY_OF_MONTH)).getLunar().getJieQi();
        boolean li = "春分".equals(nj) || "夏至".equals(nj) || "秋分".equals(nj) || "冬至".equals(nj);
        boolean jue = "立春".equals(nj) || "立夏".equals(nj) || "立秋".equals(nj) || "立冬".equals(nj);
        String w0 = warnOf(mz0, a.gz, li, jue), w1 = mz1 == mz0 ? w0 : warnOf(mz1, a.gz, li, jue);
        if (mz1 == mz0 || (w0 == null && w1 == null)) a.warn = w0;
        else if (w0 != null && w0.equals(w1)) a.warn = w0;
        else a.warn = (w0 != null ? "交節前：" + w0 : "") + (w0 != null && w1 != null ? "　" : "") + (w1 != null ? "交節後：" + w1 : "");
        int sea = season(mz1);
        String z = a.gz.substring(1);
        if (a.gz.equals(new String[]{"戊寅", "甲午", "戊申", "甲子"}[sea])) a.marks.add("天赦日");
        if (new String[]{"亥子", "寅卯", "巳午", "申酉"}[sea].contains(z)) a.marks.add("刀砧");
        if ("壬寅壬午庚午甲寅乙卯己卯".indexOf(a.gz) % 2 == 0) a.marks.add("勿探病");
    }

    /** 宜忌的用詞換成台灣的說法（只換字）；換完重複的不再加。 */
    private static void addTerm(List<String> l, String s) {
        switch (s) {
            case "納采": s = "提親"; break;
            case "訂盟": s = "文定"; break;
            case "移徙": s = "搬家"; break;
            case "立券": s = "簽約"; break;
            case "冠笄": s = "成年禮"; break;
            case "造畜稠": s = "搭畜舍"; break;
            default:
        }
        if (!l.contains(s)) l.add(s);
    }

    private static void add(Almanac a, boolean on, String name) {
        if (on) a.fests.add(name);
    }

    private static long nowKey = -1;
    private static Almanac nowCache;

    /** 主畫面：現在。23:00 以後農曆、宜忌算下一天，國曆節日仍照今天。 */
    static Almanac now(Calendar now) {
        int hour = now.get(Calendar.HOUR_OF_DAY);
        long key = (now.get(Calendar.YEAR) * 400L + now.get(Calendar.DAY_OF_YEAR)) * 24 + hour;
        if (key == nowKey && nowCache != null) return nowCache;
        Calendar l = (Calendar) now.clone();
        if (hour >= 23) l.add(Calendar.DAY_OF_MONTH, 1);
        Almanac lunar = day(l.get(Calendar.YEAR), l.get(Calendar.MONTH) + 1, l.get(Calendar.DAY_OF_MONTH));
        Almanac solar = day(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH));
        Almanac a = new Almanac();
        a.y = solar.y;
        a.m = solar.m;
        a.d = solar.d;
        a.year = lunar.year;
        a.zodiac = lunar.zodiac;
        a.month = lunar.month;
        a.dayText = lunar.dayText;
        a.date = lunar.date;
        a.day = lunar.day;
        a.lunarMonth = lunar.lunarMonth;
        a.term = lunar.term;
        a.nextTerm = lunar.nextTerm;
        a.yiList.addAll(lunar.yiList);
        a.jiList.addAll(lunar.jiList);
        a.chong = lunar.chong;
        a.hours = lunar.hours;
        a.gz = lunar.gz;
        a.jian = lunar.jian;
        a.xiu = lunar.xiu;
        a.warn = lunar.warn;
        a.marks.addAll(lunar.marks);
        a.gods.addAll(lunar.gods);
        a.godTag = lunar.godTag;
        a.shichen = shiChen(hour);
        // 節日：國曆的看今天，農曆的看農曆日
        for (String s : solar.fests) if (isSolarFest(s)) a.fests.add(s);
        for (String s : lunar.fests) if (!isSolarFest(s) && !a.fests.contains(s)) a.fests.add(s);
        if (!a.fests.isEmpty()) a.festival = join(a.fests, "・");
        if (a.festival != null) a.tag = a.festival;
        else if (a.baiBai()) a.tag = "今日" + (a.day == 1 ? "初一" : "十五") + "・拜拜";
        else if (a.term != null) a.tag = a.term;
        else if (a.godTag != null) a.tag = a.godTag + "誕辰";
        else {
            // 明天：從農曆日再往後一天
            l.add(Calendar.DAY_OF_MONTH, 1);
            Almanac t = day(l.get(Calendar.YEAR), l.get(Calendar.MONTH) + 1, l.get(Calendar.DAY_OF_MONTH));
            if (t.festival != null) a.tag = "明天" + t.fests.get(0);
            else if (t.baiBai()) a.tag = "明天" + (t.day == 1 ? "初一" : "十五");
            else if (t.godTag != null) a.tag = "明天" + t.godTag + "誕辰";
        }
        nowKey = key;
        nowCache = a;
        return a;
    }

    private static final String SOLAR_FESTS = " 元旦 西洋情人節 和平紀念日 婦女節 植樹節 兒童節 勞動節 母親節 父親節 教師節 國慶日 臺灣光復節 萬聖節 平安夜 聖誕節 跨年夜 ";

    private static boolean isSolarFest(String s) {
        return SOLAR_FESTS.contains(" " + s + " ");
    }

    private static String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() > 0 ? sep : "").append(s);
        return sb.toString();
    }

    // 農民曆用字很少：成對列出「簡體、正體」
    private static final String PAIRS = "动動纳納财財开開斋齋会會亲親进進盖蓋栋棟竖豎庙廟谢謝词詞讼訟诉訴订訂结結网網猎獵渔漁补補扫掃坏壞诸諸"
            + "经經络絡酝醞酿釀养養种種归歸宁寧问問带帶头頭疗療针針医醫绘繪仓倉栖棲门門硙磑筑築帐帳寿壽殓殮启啟钻鑽坟墳涂塗饰飾墙牆"
            + "习習艺藝学學货貨产產机機无無岁歲鸡雞龙龍马馬猪豬腊臘惊驚蛰蟄满滿处處东東冲沖复復对對鱼魚乐樂礼禮灯燈药藥园園车車书書"
            + "个個为為闭閉关關离離见見贵貴间間时時义義过過传傳厨廚献獻祷禱愿願赏賞执執鸣鳴兴興举舉达達远遠迁遷发發余餘庆慶缘緣馀餘"
            + "丧喪挂掛桥橋厕廁断斷蚁蟻闰閏"
            + "绿綠黄黃蜡蠟杨楊雳靂长長驿驛钗釵钏釧炉爐剑劍锋鋒涧澗内內酱醬张張轸軫库庫娄婁虚虛毕畢参參";

    static String hant(String s) {
        if (s == null) return "";
        s = s.replace("理发", "理髮").replace("上梁", "上樑").replace("谷雨", "穀雨").replace("雇佣", "僱傭");
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int k = PAIRS.indexOf(ch);
            sb.append(k >= 0 && (k & 1) == 0 ? PAIRS.charAt(k + 1) : ch);
        }
        return sb.toString();
    }
}
