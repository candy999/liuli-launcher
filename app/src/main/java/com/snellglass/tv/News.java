package com.snellglass.tv;

import android.content.Context;
import android.os.SystemClock;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.util.ArrayList;

/**
 * 各國公共媒體與獨立媒體的新聞標題，加上事實查核、「知識與自然」（科學、生態、公衛、歷史上的今天）和新住民母語的來源：使用者訂閱哪幾家，電視就直接去抓那幾家公開的 RSS
 * （啟動器只是閱讀器，不經手、不轉發），只取標題、RSS 附的摘要和原文連結，照原樣顯示並標明來源，不另外抓網頁、不改寫。簡體的來源用 [Zh] 轉成繁體字形。
 * 有人在看才抓，一般每家 20 分鐘一次（更新慢或限制多的來源隔久一點）；抓不到就留著舊的。
 */
final class News {
    static final class Src {
        /** 名稱、國家、性質（公共媒體／政府出資的說明）、RSS 位址；simp＝原文是簡體。 */
        final String name, country, kind, url, lang;
        final boolean simp;
        /** 設定裡分開列的組：見 GROUPS。沒指定的話中文的是 0（新聞）、其他語言是 4（外語新聞）。 */
        int group = -1;
        /** 只留這幾個分類的（8視界：只要新聞，不要娛樂）；有這幾個分類的不要；標題符合這個樣式的不要。比對的是 RSS 每一則的 <category>。 */
        String[] only, skip;
        String drop;
        /** 預設不訂閱（更新太慢的）。 */
        boolean off;
        /** 幾分鐘抓一次；最多列幾則（0＝不限）；超過幾天的不列（0＝不限）；來源沒有照新到舊排，要自己排。 */
        int every = 20, cap, age;
        boolean sort;
        /** 這個站要用的 User-Agent（維基要求寫明是什麼程式）；讀取逾時（毫秒）。 */
        String ua = "Mozilla/5.0";
        int timeout = 20000;

        Src know() {
            return in(2);
        }

        Src in(int g) {
            group = g;
            return this;
        }

        Src only(String... cats) {
            only = cats;
            return this;
        }

        Src skip(String... cats) {
            skip = cats;
            return this;
        }

        Src drop(String regex) {
            drop = regex;
            return this;
        }

        Src off() {
            off = true;
            return this;
        }

        Src every(int minutes) {
            every = minutes;
            return this;
        }

        Src cap(int n) {
            cap = n;
            return this;
        }

        Src age(int days) {
            age = days;
            return this;
        }

        Src sorted() {
            sort = true;
            return this;
        }

        Src slow() {
            timeout = 45000;
            return this;
        }

        Src ua(String s) {
            ua = s;
            return this;
        }

        Src(String name, String country, String kind, String url, boolean simp) {
            this(name, country, kind, url, ZH, simp);
        }

        /** 不是中文的來源：lang 寫那個語言自己的名字（English、日本語…）。 */
        Src(String name, String country, String kind, String url, String lang) {
            this(name, country, kind, url, lang, false);
        }

        private Src(String name, String country, String kind, String url, String lang, boolean simp) {
            this.name = name;
            this.country = country;
            this.kind = kind;
            this.url = url;
            this.lang = lang;
            this.simp = simp;
        }

        int group() {
            return group >= 0 ? group : lang == ZH ? 0 : 4;
        }
    }

    /** 設定 → 新聞 裡的分組：名稱、說明。來源在 SRC 裡照這個順序排。 */
    static final String[][] GROUPS = {
            {"中文新聞", "台灣、港澳、東亞、東南亞和各國媒體的中文版；預設全部訂閱"},
            {"事實查核", "查的是網路上流傳的訊息；預設訂閱"},
            {"知識與自然", "科學、生態、公衛、歷史上的今天；預設訂閱"},
            {"新住民母語", "越南、印尼、菲律賓、泰國、緬甸、柬埔寨、寮國、馬來西亞、印度；預設不訂閱"},
            {"外語新聞", "各國公共媒體的英文、日文、韓文、德文、法文版；預設不訂閱"},
            {"外語事實查核", "日本、英國、美國的查核單位；預設不訂閱"},
            {"外語科學與自然", "太空、地球科學、環境；預設不訂閱"}};

    static final String ZH = "中文";
    private static final String BROWSER = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";

    private static final String READER = "LiuliLauncher/2 (Android TV feed reader)";

    static final Src[] SRC = {
            // 排序：先照組（GROUPS），組裡從台灣往外：港澳 → 東亞 → 東南亞 → 大洋洲 → 歐洲 → 美洲；同一地先公共媒體、通訊社，再非營利，再民營。
            // 標記寫的是「性質・出資（・主題）」，不寫更新頻率。中文的預設訂閱，其他語言預設不訂閱。
            // ---- 0 中文新聞
            new Src("公視新聞", "台灣", "公共媒體", "https://news.pts.org.tw/xml/newsfeed.xml", false),
            new Src("中央社", "台灣", "國家通訊社・政府出資", "https://feeds.feedburner.com/rsscna/intworld", false),
            new Src("報導者", "台灣", "非營利・捐款", "https://www.twreporter.org/a/rss2.xml", false),
            new Src("焦點事件", "台灣", "獨立媒體・小額捐款・勞工與社運", "https://eventsinfocus.org/feed", false),
            new Src("疾管署", "台灣", "政府機關・公共衛生", "https://www.cdc.gov.tw/RSS/RssXml/Hh094B49-DRwe2RR4eFfrQ?type=1", false),
            new Src("明報", "香港", "商業報紙", "https://news.mingpao.com/rss/pns/s00001.xml", false),
            new Src("獨立媒體", "香港", "獨立網媒・捐款", "https://www.inmediahk.net/rss.xml", false),
            // 集誌社擋瀏覽器樣子的 User-Agent（回 520），照實寫是閱讀器就可以；Podcast 是每週回顧的節目，不列
            new Src("集誌社", "香港", "獨立媒體・讀者訂閱", "https://thecollectivehk.com/feed/", false).ua(READER).skip("Podcast"),
            // 綠豆的 RSS 裡節目（標題是 EP 開頭）和漫畫比報導多，這兩種不列
            new Src("綠豆", "海外港人", "獨立媒體・讀者贊助", "https://greenbean.media/feed/", false).every(60).skip("漫畫", "Columns").drop("(?i)^EP ?[0-9]+.*"),
            // 端傳媒：RSS 沒有標哪幾篇要付費，只能照分類拿掉不是報導的（播客、每週摘要、活動、導讀、轉載別家的）
            new Src("端傳媒", "新加坡", "民營・會員訂閱", "https://theinitium.com/feed/", false).every(60).skip("播客", "端周報", "活動", "編輯導讀", "精選", "碎片交換所"),
            // 只給「Mozilla/5.0」會回 403
            new Src("中國數字時代", "美國", "非營利・捐款・中國網路審查紀錄", "https://chinadigitaltimes.net/chinese/feed/", true).ua(READER),
            // NHK World 沒有 RSS：這是它繁體中文新聞頁自己載入的資料檔（JSON），格式或位址可能說改就改
            new Src("NHK World", "日本", "公共媒體", "https://www3.nhk.or.jp/nhkworld/data/zt/news/all.json", false),
            new Src("共同社", "日本", "非營利通訊社・報社合組", "https://tchina.kyodonews.net/rss/news.xml", false),
            new Src("KBS World", "韓國", "公共媒體", "https://world.kbs.co.kr/rss/rss_news.htm?lang=c", true),
            new Src("韓聯社", "韓國", "國家通訊社・政府出資", "https://cn.yna.co.kr/RSS/news.xml", true),
            // 8視界是新傳媒（Mediacorp，淡馬錫持有）的中文新聞網，RSS 的 generator 寫的就是 Mediacorp。混了娛樂和體育：只留這四個分類（RSS 裡的分類是簡體）
            new Src("8視界", "新加坡", "國有媒體集團（新傳媒）", "https://www.8world.com/api/v1/rss-outbound-feed?_format=xml", true).only("新加坡", "国际", "中港台", "财经"),
            new Src("當今大馬", "馬來西亞", "民營獨立媒體・讀者訂閱", "https://www.malaysiakini.com/rss/zh/news.rss", true),
            new Src("越通社", "越南", "國家通訊社", "https://zh.vietnamplus.vn/rss/home.rss", true),
            new Src("ABC 中文", "澳洲", "公共媒體", "https://www.abc.net.au/news/feed/8537074/rss.xml", true),
            new Src("德國之聲 DW", "德國", "公共媒體・政府預算", "https://rss.dw.com/rdf/rss-chi-all", true),
            new Src("法廣 RFI", "法國", "公共媒體・政府預算", "https://www.rfi.fr/tw/rss", false),
            new Src("BBC 中文", "英國", "公共媒體", "https://feeds.bbci.co.uk/zhongwen/trad/rss.xml", false),
            // 紐時中文網的 RSS 不是照時間排的
            new Src("紐約時報中文網", "美國", "民營報紙・訂閱制", "https://cn.nytimes.com/rss/zh-hant/", false).sorted(),
            new Src("美國之音 VOA", "美國", "政府媒體・國會撥款", "https://www.voachinese.com/api/", true),
            new Src("自由亞洲 RFA", "美國", "非營利・國會撥款", "https://www.rfa.org/mandarin/rss2.xml", true),
            // ---- 1 事實查核：查的是網路上流傳的訊息，不是替上面各家的新聞打分數；判定是查核單位自己寫的
            new Src("事實查核中心", "台灣", "事實查核・非營利", "https://tfc-taiwan.org.tw/fact-check-reports/feed/", false).in(1),
            new Src("MyGoPen", "台灣", "事實查核・民營公司", "https://www.mygopen.com/feeds/posts/default?alt=rss&max-results=8", false).in(1),
            // ---- 2 知識與自然：不是每天的新聞，是科學、生態、公衛的報導
            new Src("我們的島", "台灣", "公共媒體・環境", "https://ourisland.pts.org.tw/rss.xml", false).know().every(180).slow(),
            new Src("科技新報", "台灣", "民營・廣告・自然科學", "https://technews.tw/category/natural-science/feed/", false).know(),
            new Src("CASE 報科學", "台灣", "大學（臺大）・科學", "https://case.ntu.edu.tw/blog/?feed=rss2", false).know().every(120).slow(),
            new Src("研之有物", "台灣", "中央研究院・科學", "https://research.sinica.edu.tw/feed/", false).know().every(720),
            new Src("窩窩", "台灣", "民營獨立媒體・訂閱與募資・動物與保育", "https://wuo-wuo.com/?format=feed&type=rss", false).know().every(120),
            // 林業保育署一次給八千多則（三十幾 MB）：get() 只讀前面一段就斷線，所以隔久一點再抓
            new Src("林業保育署", "台灣", "政府機關・林業與保育", "https://www.forest.gov.tw/data/rss//0004546", false).know().every(180),
            new Src("臺北天文館", "台灣", "政府機關・天文", "https://www.tam.gov.taipei/OpenData.aspx?SN=BEF223EDDC0FDFF2", false).know().every(360).age(120),
            new Src("聯合國新聞・衛生", "聯合國", "國際組織・衛生", "https://news.un.org/feed/subscribe/zh/news/topic/health/feed/rss.xml", true).know().every(120),
            new Src("聯合國新聞・氣候", "聯合國", "國際組織・氣候", "https://news.un.org/feed/subscribe/zh/news/topic/climate-change/feed/rss.xml", true).know().every(120),
            // 維基一天一則、舊的排前面；短時間連續抓會被擋，所以半天抓一次，最多留三十天（來源給幾天就幾天）
            new Src("歷史上的今天", "維基百科", "志工編寫的百科", "https://zh.wikipedia.org/w/api.php?action=featuredfeed&feed=onthisday&feedformat=atom", true)
                    .know().every(720).cap(30).sorted().ua(READER),
            // ---- 3 新住民母語：照在臺人數排（越南、印尼、菲律賓、泰國），再來其他新南向國家。報的是母國和國際新聞。
            // 「國家」那一欄寫的是這個語言的國家；媒體本身在哪一國寫在性質後面的括號裡。越南境內的媒體都受黨和政府管理，照實標明。
            new Src("BBC Tiếng Việt", "越南", "公共媒體（英國）", "https://feeds.bbci.co.uk/vietnamese/rss.xml", "Tiếng Việt").in(3),
            new Src("RFI Tiếng Việt", "越南", "公共媒體・政府預算（法國）", "https://www.rfi.fr/vi/rss", "Tiếng Việt").in(3).drop("(?i)^NGHE ĐÀI$"),
            new Src("KBS World Tiếng Việt", "越南", "公共媒體（韓國）", "https://world.kbs.co.kr/rss/rss_news.htm?lang=v", "Tiếng Việt").in(3),
            new Src("RFA Tiếng Việt", "越南", "非營利・國會撥款（美國）", "https://www.rfa.org/vietnamese/rss2.xml", "Tiếng Việt").in(3),
            new Src("VnExpress", "越南", "越南境內媒體・受政府管理", "https://vnexpress.net/rss/tin-moi-nhat.rss", "Tiếng Việt").in(3),
            new Src("Tuổi Trẻ", "越南", "越南境內媒體・受政府管理", "https://tuoitre.vn/rss/tin-moi-nhat.rss", "Tiếng Việt").in(3),
            new Src("BBC Indonesia", "印尼", "公共媒體（英國）", "https://feeds.bbci.co.uk/indonesia/rss.xml", "Bahasa Indonesia").in(3),
            new Src("KBS World Indonesia", "印尼", "公共媒體（韓國）", "https://world.kbs.co.kr/rss/rss_news.htm?lang=i", "Bahasa Indonesia").in(3),
            new Src("Tempo", "印尼", "上市民營媒體（印尼）", "https://rss.tempo.co/nasional", "Bahasa Indonesia").in(3),
            new Src("CNN Indonesia", "印尼", "商業媒體（印尼）", "https://www.cnnindonesia.com/nasional/rss", "Bahasa Indonesia").in(3),
            new Src("Rappler", "菲律賓", "民營獨立媒體（菲律賓）", "https://www.rappler.com/feed/", "English").in(3),
            new Src("GMA News", "菲律賓", "商業電視台（菲律賓）", "https://data.gmanetwork.com/gno/rss/news/feed.xml", "English").in(3),
            new Src("Philstar", "菲律賓", "商業報紙（菲律賓）", "https://www.philstar.com/rss/headlines", "English").in(3),
            new Src("BBC Thai", "泰國", "公共媒體（英國）", "https://feeds.bbci.co.uk/thai/rss.xml", "ไทย").in(3),
            new Src("Prachatai", "泰國", "非營利・捐款（泰國）", "https://prachatai.com/rss.xml", "ไทย").in(3).every(60),
            new Src("Bangkok Post", "泰國", "商業報紙（泰國）", "https://www.bangkokpost.com/rss/data/topstories.xml", "English").in(3),
            new Src("RFA Burmese", "緬甸", "非營利・國會撥款（美國）", "https://www.rfa.org/burmese/rss2.xml", "မြန်မာ").in(3),
            new Src("Irrawaddy", "緬甸", "流亡獨立媒體・捐助", "https://burma.irrawaddy.com/feed", "မြန်မာ").in(3),
            new Src("DVB", "緬甸", "流亡非營利媒體（設在泰國）", "https://burmese.dvb.no/feed", "မြန်မာ").in(3),
            new Src("RFI Khmer", "柬埔寨", "公共媒體・政府預算（法國）", "https://www.rfi.fr/km/rss", "ខ្មែរ").in(3),
            new Src("RFA Lao", "寮國", "非營利・國會撥款（美國）", "https://www.rfa.org/lao/rss2.xml", "ລາວ").in(3).every(120),
            new Src("Malaysiakini", "馬來西亞", "民營獨立媒體・讀者訂閱", "https://www.malaysiakini.com/rss/my/news.rss", "Bahasa Melayu").in(3),
            new Src("BBC Hindi", "印度", "公共媒體（英國）", "https://feeds.bbci.co.uk/hindi/rss.xml", "हिन्दी").in(3),
            new Src("The Hindu", "印度", "民營報紙（印度）", "https://www.thehindu.com/news/national/feeder/default.rss", "English").in(3),
            // ---- 4 外語新聞
            new Src("Focus Taiwan", "台灣", "國家通訊社・政府出資", "https://feeds.feedburner.com/rsscna/engnews", "English"),
            new Src("HKFP", "香港", "非營利・捐款", "https://hongkongfp.com/feed/", "English"),
            new Src("KBS World English", "韓國", "公共媒體", "https://world.kbs.co.kr/rss/rss_news.htm?lang=e", "English"),
            new Src("Yonhap", "韓國", "國家通訊社・政府出資", "https://en.yna.co.kr/RSS/news.xml", "English"),
            new Src("연합뉴스", "韓國", "國家通訊社・政府出資", "https://www.yna.co.kr/rss/news.xml", "한국어"),
            new Src("ABC News", "澳洲", "公共媒體", "https://www.abc.net.au/news/feed/51120/rss.xml", "English"),
            new Src("DW English", "德國", "公共媒體・政府預算", "https://rss.dw.com/rdf/rss-en-all", "English"),
            new Src("DW Deutsch", "德國", "公共媒體・政府預算", "https://rss.dw.com/rdf/rss-de-all", "Deutsch"),
            new Src("tagesschau", "德國", "公共媒體", "https://www.tagesschau.de/index~rss2.xml", "Deutsch"),
            new Src("RFI English", "法國", "公共媒體・政府預算", "https://www.rfi.fr/en/rss", "English"),
            new Src("France 24 English", "法國", "公共媒體・政府預算", "https://www.france24.com/en/rss", "English"),
            new Src("RFI Français", "法國", "公共媒體・政府預算", "https://www.rfi.fr/fr/rss", "Français"),
            new Src("France 24 Français", "法國", "公共媒體・政府預算", "https://www.france24.com/fr/rss", "Français"),
            new Src("BBC News", "英國", "公共媒體", "https://feeds.bbci.co.uk/news/rss.xml", "English"),
            new Src("VOA English", "美國", "政府媒體・國會撥款", "https://www.voanews.com/api/", "English"),
            new Src("RFA English", "美國", "非營利・國會撥款", "https://www.rfa.org/english/rss2.xml", "English"),
            new Src("NPR", "美國", "非營利公共媒體", "https://feeds.npr.org/1001/rss.xml", "English"),
            new Src("PBS NewsHour", "美國", "非營利公共媒體", "https://www.pbs.org/newshour/feeds/rss/headlines", "English"),
            new Src("ProPublica", "美國", "非營利・捐款・調查報導", "https://www.propublica.org/feeds/propublica/main", "English"),
            new Src("CBC News", "加拿大", "公共媒體", "https://www.cbc.ca/webfeed/rss/rss-topstories", "English"),
            new Src("Radio-Canada", "加拿大", "公共媒體", "https://ici.radio-canada.ca/rss/4159", "Français"),
            // ---- 5 外語事實查核
            new Src("日本ファクトチェックセンター", "日本", "事實查核・非營利", "https://www.factcheckcenter.jp/feed", "日本語").in(5),
            new Src("Full Fact", "英國", "事實查核・非營利", "https://fullfact.org/feed/", "English").in(5),
            new Src("FactCheck.org", "美國", "事實查核・大學", "https://www.factcheck.org/feed/", "English").in(5),
            // ---- 6 外語的科學、太空、自然。挑的標準：報導而不是評論、沒有業配、文章不用付費就能讀。
            new Src("sorae", "日本", "民營・廣告・太空", "https://sorae.info/feed", "日本語").in(6).every(60),
            new Src("ESA", "歐洲", "多國政府機構・太空", "https://www.esa.int/rss/latest-news-homepage.rss", "English").in(6).every(120),
            new Src("Deutschlandfunk Wissen", "德國", "公共媒體・科學", "https://www.deutschlandfunk.de/wissen-106.rss", "Deutsch").in(6).every(60),
            new Src("CNRS Le Journal", "法國", "政府研究機構・科學", "https://lejournal.cnrs.fr/rss", "Français").in(6).every(360),
            new Src("NASA 每日天文圖", "美國", "政府機關・天文", "https://science.nasa.gov/feed/apod-basic/", "English").in(6).every(360),
            new Src("Quanta Magazine", "美國", "非營利・基金會出資・科學", "https://www.quantamagazine.org/feed/", "English").in(6).every(360),
            new Src("Science News", "美國", "非營利學會・科學", "https://www.science.org/rss/news_current.xml", "English").in(6).every(60),
            new Src("Smithsonian Magazine", "美國", "國家博物館機構・歷史與自然", "https://www.smithsonianmag.com/rss/latest_articles/", "English").in(6).every(60),
            // 這兩家只給「Mozilla/5.0」會回 403
            new Src("Mongabay", "美國", "非營利・捐款・環境", "https://news.mongabay.com/feed/", "English").in(6).every(60).ua(BROWSER),
            new Src("Eos", "美國", "非營利學會・地球科學", "https://eos.org/feed", "English").in(6).every(120).ua(BROWSER)};

    /**
     * 訂閱狀態是一串位元（第 i 個＝SRC[i]），每 64 家一個 long。這些陣列一律當成不能改的：要改就用 with() 換一份新的，
     * 所以別的執行緒拿到的那一份不會改到一半。ALL＝全部；DEFAULT＝預設訂閱的（中文的）。
     */
    static final long[] ALL = new long[(SRC.length + 63) / 64], DEFAULT = new long[ALL.length];

    static {
        for (int i = 0; i < SRC.length; i++) {
            ALL[i >> 6] |= 1L << (i & 63);
            if (SRC[i].lang == ZH && !SRC[i].off) DEFAULT[i >> 6] |= 1L << (i & 63);
        }
    }

    static boolean on(long[] m, int i) {
        return (m[i >> 6] >> (i & 63) & 1) != 0;
    }

    /** 第 i 家改成訂閱／不訂閱後的新狀態（原本那一份不動）。 */
    static long[] with(long[] m, int i, boolean v) {
        long[] n = m.clone();
        if (v) n[i >> 6] |= 1L << (i & 63);
        else n[i >> 6] &= ~(1L << (i & 63));
        return n;
    }

    /** 訂閱了幾家；below＝只算排在第 below 家前面的（-1＝全部）。 */
    static int count(long[] m, int below) {
        int n = 0;
        for (int i = 0, end = below < 0 ? SRC.length : below; i < end; i++) if (on(m, i)) n++;
        return n;
    }

    volatile long[] mask = DEFAULT;
    /** 簡體原文要不要轉成繁體字形（設定裡可以關）。 */
    static volatile boolean s2t = true;

    /** 設定改了（簡轉繁開關）：下一輪全部重抓。 */
    void refresh() {
        java.util.Arrays.fill(at, 0);
    }

    static final class Item {
        final int src;
        final String title, link, img;       // img＝RSS 附的配圖網址，沒有就是 ""

        /** 發布時間（毫秒，0＝來源沒給或看不懂）；作者（來源沒給就是 ""）。 */
        final long time;
        final String by;
        /** 標題最前面「【錯誤】」這種標記（查核單位的判定、媒體自己的欄目名），拿掉括號；沒有就是 ""。 */
        final String tag;
        /** RSS 裡附的內文或摘要（純文字、段落用換行分開）；沒附就是 ""。只有 RSS 給的這些，不另外去抓網頁。 */
        final String text;

        Item(int src, String title, String link, String img, long time, String by, String tag, String text) {
            this.tag = tag;
            this.text = text == null ? "" : text;
            this.src = src;
            this.title = title;
            this.link = link;
            this.img = img == null ? "" : img;
            this.time = time;
            this.by = by == null ? "" : by;
        }
    }

    private static final int PER = 7;
    private final Item[][] bySrc = new Item[SRC.length][];
    private final long[] at = new long[SRC.length];
    /** 每家要幾則（預設 PER，新聞頁往下按到底每次再加 PER）；done＝那一家的 RSS 已經給到底了。 */
    private final int[] want = new int[SRC.length];
    private final boolean[] done = new boolean[SRC.length];
    private static final int MAX = 60;

    /** 這一家再多載 PER 則；回傳 false＝已經到底（RSS 就只給這麼多）。 */
    boolean more(int i) {
        if (done[i] || want[i] >= MAX) return false;
        want[i] = Math.max(PER, want[i]) + PER;
        at[i] = 0;
        synchronized (this) {
            notifyAll();
        }
        return true;
    }

    boolean ended(int i) {
        return done[i] || want[i] >= MAX;
    }
    /** 各家輪流排：每家第一則、每家第二則…；null＝還沒抓到任何一則。 */
    volatile Item[] items;
    /** 每一家自己的那幾則（[來源][第幾則]，還沒抓到的是 null）；每次更新換一份新的陣列。 */
    volatile Item[][] lists = new Item[SRC.length][];
    volatile int seq;
    volatile long touched;
    private Thread thread;
    private final java.util.concurrent.ExecutorService feedPool = java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "news-feed");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Context ctx;

    News(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    synchronized void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "news");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void loop() {
        Zh.load(ctx);
        while (true) {
            try {
                if (SystemClock.uptimeMillis() - touched > 5000) {
                    Thread.sleep(2000);
                    continue;
                }
                long now = SystemClock.elapsedRealtime();
                for (int i = 0; i < SRC.length; i++) {
                    if (!on(mask, i)) {         // 沒訂閱的不連線
                        if (bySrc[i] != null) {
                            bySrc[i] = null;
                            at[i] = 0;
                            mix();
                        }
                        continue;
                    }
                    if (at[i] != 0 && now - at[i] < (bySrc[i] == null ? Math.min(SRC[i].every, 3) * 60_000L : SRC[i].every * 60_000L)) continue;
                    at[i] = now;
                    final int k = i;
                    feedPool.execute(() -> {             // 各家同時抓：一家慢不會卡住後面的
                        try {
                            int w = Math.max(PER, want[k]);
                            Item[] a = parse(k, get(SRC[k]), w);
                            done[k] = a.length < w;
                            if (a.length > 0) {
                                bySrc[k] = a;
                                mix();                   // 抓到一家就先排出來，不等全部
                                pic(a[0].img);           // 第一則的配圖先抓好
                            }
                        } catch (Throwable e) {
                            android.util.Log.w("SnellGlass", "news " + SRC[k].name + ": " + e);
                        }
                    });
                }
                synchronized (this) {
                    wait(2000);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static final long SEED = System.nanoTime();

    private synchronized void mix() {
        ArrayList<Item> out = new ArrayList<>();
        // 一輪＝每一家各出一則（第 r 輪出各家的第 r 則），輪到的先後每一輪都洗牌：不會老是同一家開頭，但一輪裡每家都會輪到。
        // 洗牌的種子在這次開機期間固定，所以中途有哪一家更新，已經排好的順序不會整個換掉。
        for (int r = 0; r < PER; r++) {
            ArrayList<Integer> order = new ArrayList<>();
            for (int i = 0; i < bySrc.length; i++) order.add(i);
            java.util.Collections.shuffle(order, new java.util.Random(SEED + r * 7919L));
            for (int i : order) {
                Item[] a = bySrc[i];
                if (a != null && r < a.length) out.add(a[r]);
            }
        }
        items = out.toArray(new Item[0]);
        lists = bySrc.clone();
        seq++;
    }

    /** 一份 RSS／RDF／Atom（或 NHK World 的 JSON）→ 前幾則的標題與連結。 */
    static Item[] parse(int src, String xml, int max) throws Exception {
        return parse(src, SRC[src], xml, max);
    }

    /** s＝這份是哪個來源（不一定在 SRC 裡：藝文新聞也用這個讀）。 */
    static Item[] parse(int src, Src s, String xml, int max) throws Exception {
        final int want = s.cap > 0 ? Math.min(max, s.cap) : max;
        // 要自己排、或要濾掉舊的：先多讀一些再挑
        Item[] all = parse0(src, s, xml, s.sort || s.age > 0 ? Math.max(40, want) : want);
        if (s.age > 0) {
            long cut = System.currentTimeMillis() - s.age * 86400_000L;
            ArrayList<Item> keep = new ArrayList<>();
            for (Item it : all) if (it.time == 0 || it.time >= cut) keep.add(it);
            all = keep.toArray(new Item[0]);
        }
        if (s.sort) java.util.Arrays.sort(all, (x, y) -> Long.compare(y.time, x.time));
        return all.length > want ? java.util.Arrays.copyOf(all, want) : all;
    }

    private static Item[] parse0(int src, Src s, String xml, int max) throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        if (xml.startsWith("{")) {
            org.json.JSONArray a = new org.json.JSONObject(xml).getJSONArray("data");
            for (int i = 0; i < a.length() && out.size() < max; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String title = o.optString("title").trim(), url = o.optString("page_url");
                org.json.JSONObject th = o.optJSONObject("thumbnails");
                String im = th == null ? "" : th.optString("middle");
                if (im.startsWith("/")) im = "https://www3.nhk.or.jp" + im;
                long when = 0;
                try {
                    when = Long.parseLong(o.optString("updated_at", "0"));
                } catch (Exception ignored) {
                }
                if (!title.isEmpty()) out.add(new Item(src, title, url.startsWith("/") ? "https://www3.nhk.or.jp" + url : url, im, when, "", "", o.optString("description").trim()));
            }
            return out.toArray(new Item[0]);
        }
        boolean atom = xml.contains("<entry");
        String open = atom ? "<entry" : "<item", close = atom ? "</entry>" : "</item>";
        int p = 0;
        while (out.size() < max) {
            int a = xml.indexOf(open, p);
            if (a < 0) break;
            char nx = a + open.length() < xml.length() ? xml.charAt(a + open.length()) : ' ';
            if (nx != '>' && nx != ' ') {               // DW 的 RDF 前面有一段 <items> 目錄，不是一則新聞
                p = a + open.length();
                continue;
            }
            int b = xml.indexOf(close, a);
            if (b < 0) break;
            p = b + close.length();
            String it = xml.substring(a, b), title = clean(tag(it, "title")), link = clean(tag(it, "link"));
            if (link.isEmpty()) {                       // Atom：<link rel="alternate" href="…"/>
                int h = it.indexOf("href=\"", Math.max(0, it.indexOf("<link")));
                int e = h < 0 ? -1 : it.indexOf('"', h + 6);
                if (e > 0) link = it.substring(h + 6, e);
            }
            if (title.indexOf('<') >= 0) title = clean(title.replaceAll("<[^>]{0,300}>", ""));      // 焦點事件的標題外面包了一層連結
            if (!wanted(s, it, title)) continue;
            if (title.isEmpty() || title.contains("外汇牌价") || title.contains("外匯牌價")) continue;      // KBS 每天一則匯率表，不是新聞
            if (title.matches("[0-9]{4}年[0-9]{1,2}月[0-9]{1,2}日")) continue;      // 聯合國新聞的每日摘要，標題只有日期
            if (title.startsWith("[")) {                // 央廣的標題前面有「[國際] 」
                int e = title.indexOf(']');
                if (e > 0 && e < 8) title = title.substring(e + 1).trim();
            }
            if (s.simp && s2t) title = Zh.s2t(title);
            String mark = "";
            if (title.startsWith("【")) {
                int e = title.indexOf('】');
                if (e > 1 && e <= 6 && e + 1 < title.length() && !title.substring(1, e).matches(".*[0-9/].*")) {
                    mark = title.substring(1, e);
                    title = title.substring(e + 1).trim();
                }
            }
            String date = tag(it, "pubDate");
            if (date.isEmpty()) date = tag(it, "dc:date");
            if (date.isEmpty()) date = tag(it, "updated");
            if (date.isEmpty()) date = tag(it, "published");
            String im = image(it).replace("/s72-c/", "/s640/");       // Blogger（MyGoPen）給的是 72 像素小圖，換成大的
            if (im.isEmpty()) im = inline(it);
            out.add(new Item(src, title, link, im, when(clean(date)), author(s, it), mark, body(s, it, title)));
        }
        return out.toArray(new Item[0]);
    }

    private static final java.util.regex.Pattern CATEGORY = java.util.regex.Pattern.compile("<category\\b[^>]*>(.*?)</category>", java.util.regex.Pattern.DOTALL);

    /** 這一則照來源的篩選規則要不要列（only／skip 比對 RSS 的 <category>，drop 比對標題）。沒有規則的來源一律列。 */
    private static boolean wanted(Src s, String it, String title) {
        if (s.drop != null && title.matches(s.drop)) return false;
        if (s.only == null && s.skip == null) return true;
        boolean hit = false;
        java.util.regex.Matcher m = CATEGORY.matcher(it);
        while (m.find()) {
            String c = clean(m.group(1));
            if (s.skip != null) for (String k : s.skip) if (c.contains(k)) return false;
            if (s.only != null) for (String k : s.only) if (c.equals(k)) hit = true;
        }
        return s.only == null || hit;
    }

    private static final java.util.regex.Pattern MEDIA = java.util.regex.Pattern.compile("<(?:media:thumbnail|media:content|enclosure)\\b[^>]*>");

    /** 一則裡附的配圖：media:thumbnail／media:content／enclosure 的 url（影片、聲音的不算）。 */
    private static String image(String it) {
        java.util.regex.Matcher m = MEDIA.matcher(it);
        while (m.find()) {
            String t = m.group();
            if (t.contains("type=\"audio") || t.contains("type=\"video") || t.contains("medium=\"video")) continue;
            int a = t.indexOf("url=\""), b = a < 0 ? -1 : t.indexOf('"', a + 5);
            if (b < 0) continue;
            String u = clean(t.substring(a + 5, b));
            if (u.startsWith("https://") || u.startsWith("http://")) return u;
        }
        return "";
    }

    private static final java.util.regex.Pattern IMG = java.util.regex.Pattern.compile("<img\\b[^>]{0,600}?\\bsrc=[\"']([^\"']{8,600})[\"']");

    /** 沒有另外附配圖的：用內文裡的第一張圖（我們的島、紐時中文網、維基都是這樣給的）。 */
    private static String inline(String it) {
        String raw = tag(it, "description");
        if (raw.isEmpty()) raw = tag(it, "summary");
        if (raw.isEmpty()) raw = tag(it, "content:encoded");
        if (raw.isEmpty()) return "";
        java.util.regex.Matcher m = IMG.matcher(clean(raw));
        if (!m.find()) return "";
        String u = clean(m.group(1));
        if (u.startsWith("//")) u = "https:" + u;
        return u.startsWith("https://") || u.startsWith("http://") ? u : "";
    }

    /** 內文裡不是內容的那幾行：後台的樣板字、圖片出處和記者署名、WordPress 自動加的那一句。 */
    private static boolean noise(String ln) {
        return ln.contains("標題格式設定用") || (ln.length() < 40 && ln.startsWith("想收到最新推播")) || ln.startsWith("圖片來源") || (ln.length() < 60 && (ln.startsWith("記者｜") || ln.startsWith("記者|")))
                || (ln.startsWith("The post ") && ln.contains(" appeared first on "));
    }

    /** 維基「歷史上的今天」第一行是當天的節日，用頓號隔開：拿掉其中寫明是中華人民共和國的節日（對這裡的觀眾不是「今天的節日」）。 */
    private static String holidays(String ln) {
        int c = ln.indexOf('：');
        if (c < 0 || c > 8 || !ln.substring(0, c).matches("\\d+月\\d+日")) return ln;
        StringBuilder sb = new StringBuilder(ln.substring(0, c + 1));
        int n = 0;
        for (String part : ln.substring(c + 1).split("、")) {
            if (part.trim().isEmpty() || part.contains("中華人民共和國") || part.contains("中华人民共和国")) continue;
            sb.append(n++ > 0 ? "、" : "").append(part.trim());
        }
        return n == 0 ? "" : sb.toString();
    }

    /** RSS 附的內文：content:encoded／description／summary／content，去掉 HTML 標籤，段落留換行；最多 TEXT 個字。 */
    private static String body(Src s, String it, String title) {
        String raw = tag(it, "content:encoded");
        if (raw.isEmpty()) raw = tag(it, "description");
        if (raw.isEmpty()) raw = tag(it, "summary");
        if (raw.isEmpty()) raw = tag(it, "content");
        if (raw.isEmpty()) return "";
        String t = clean(raw);                              // 拆 CDATA、把 &lt;p&gt; 還原成標籤
        t = t.replaceAll("(?is)<(script|style|figure|figcaption|iframe)[^>]*>.*?</\\1>", " ");
        t = t.replaceAll("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>|</blockquote>", "\n");
        t = t.replaceAll("<[^>]{0,2000}>", "");
        StringBuilder sb = new StringBuilder();
        for (String ln : t.split("\n")) {
            ln = clean(ln);
            int post = ln.indexOf(" The post ");
            if (post > 0 && ln.indexOf(" appeared first on ", post) > 0) ln = ln.substring(0, post).trim();
            if (ln.isEmpty() || ln.equals(title) || noise(ln)) continue;
            if (s.url.contains("feed=onthisday")) ln = holidays(ln);
            if (ln.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(ln);
            if (sb.length() > TEXT) break;
        }
        String out = sb.length() > TEXT ? sb.substring(0, TEXT) + "…" : sb.toString();
        return s.simp && s2t ? Zh.s2t(out) : out;
    }

    /** 「Wed, 09 Dec 2026 17:08:58 +0800」或「2026-12-09T17:00:53+08:00」→ 毫秒；看不懂回傳 0。 */
    static long when(String s) {
        if (s.isEmpty()) return 0;
        try {
            if (s.length() > 10 && s.charAt(4) == '-' && s.charAt(10) == 'T') {
                String t = s.endsWith("Z") ? s.substring(0, s.length() - 1) + "+0000" : s;
                int n = t.length();
                if (n > 6 && t.charAt(n - 3) == ':' && (t.charAt(n - 6) == '+' || t.charAt(n - 6) == '-')) t = t.substring(0, n - 3) + t.substring(n - 2);
                int dot = t.indexOf('.');
                if (dot > 0) t = t.substring(0, dot) + t.substring(Math.max(t.lastIndexOf('+'), t.lastIndexOf('-')));
                return new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).parse(t).getTime();
            }
            if (s.indexOf('/') > 0 && (s.endsWith("AM") || s.endsWith("PM"))) {        // Tuổi Trẻ：「12/15/2026 7:29:00 AM」，越南時間
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("M/d/yyyy h:mm:ss a", java.util.Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("GMT+7"));
                return f.parse(s).getTime();
            }
            return new java.text.SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss z", java.util.Locale.US).parse(s).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 作者：dc:creator／author（Atom 是裡面的 name）。只是媒體自己的名字（「KBS WORLD Radio」「美國之音」）就不算。 */
    private static String author(Src s, String it) {
        String a = tag(it, "dc:creator");
        if (a.isEmpty()) a = tag(it, "author");
        if (a.contains("<name")) a = tag(a, "name");
        a = clean(a);
        int p = a.indexOf('('), q = a.lastIndexOf(')');
        if (a.contains("@") && p >= 0 && q > p) a = a.substring(p + 1, q).trim();        // 「信箱 (名字)」
        else if (a.contains("@")) return "";
        if (s.simp && s2t) a = Zh.s2t(a);
        if (a.startsWith("記者：") || a.startsWith("記者:")) a = a.substring(3).trim();
        if (a.matches("[a-z0-9_.-]+")) return "";          // 後台的登入帳號（「maxchiu」），不是署名
        String up = a.toUpperCase(java.util.Locale.US);
        if (a.isEmpty() || a.length() > 30 || up.contains("KBS") || a.contains("美國之音") || up.contains("VOA") || up.contains("MYGOPEN") || a.contains(s.name)) return "";
        return a;
    }

    // ---------------------------------------------------------------- 配圖

    private static final Object FAIL = new Object();
    /** 網址 → Bitmap（好了）／FAIL（連結壞了或不是圖）／LOADING；最近用的 24 張，舊的丟掉。 */
    private final java.util.LinkedHashMap<String, Object> pics = new java.util.LinkedHashMap<String, Object>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, Object> e) {
            return size() > 24;
        }
    };
    private final java.util.concurrent.ExecutorService picPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "news-pic");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** 這張圖：好了回傳 Bitmap；還在抓或壞了回傳 null（第一次問就開始抓，抓好會讓 seq 加一）。 */
    android.graphics.Bitmap pic(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (pics) {
            Object o = pics.get(url);
            if (o instanceof android.graphics.Bitmap) return (android.graphics.Bitmap) o;
            if (o != null) return null;
            pics.put(url, Boolean.TRUE);
        }
        picPool.execute(() -> {
            Object res = FAIL;
            try {
                android.graphics.Bitmap b = fetchPic(url);
                if (b != null) res = b;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "news pic: " + e);
            }
            synchronized (pics) {
                pics.put(url, res);
            }
            seq++;
        });
        return null;
    }

    /** 這張圖確定沒有（沒附、連結壞了、不是圖）：版面就不用留位置。 */
    boolean picFailed(String url) {
        if (url == null || url.isEmpty()) return true;
        synchronized (pics) {
            return pics.get(url) == FAIL;
        }
    }

    /** 下載並驗證：要回 200、內容要真的解得出圖（錯誤頁、失效連結都會在這裡被擋掉）；縮到寬 512 以內。 */
    private static android.graphics.Bitmap fetchPic(String address) throws Exception {
        HttpURLConnection c = Net.open(address);
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) return null;
            String ct = c.getContentType();
            if (ct != null && !ct.startsWith("image/") && !ct.startsWith("application/octet-stream") && !ct.startsWith("binary/")) return null;
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 4_000_000) return null;
            }
            byte[] d = bo.toByteArray();
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length, o);
            if (o.outWidth < 40 || o.outHeight < 40) return null;          // 解不出來，或是 1×1 的追蹤點
            int ss = 1;
            while (o.outWidth / (ss * 2) >= 512) ss *= 2;
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = ss;
            o.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            return android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length, o);
        } finally {
            c.disconnect();
        }
    }

    private static String tag(String s, String name) {
        int a = s.indexOf("<" + name);
        if (a < 0) return "";
        a = s.indexOf('>', a);
        int b = s.indexOf("</" + name + ">", a);
        return a < 0 || b < 0 ? "" : s.substring(a + 1, b);
    }

    private static String clean(String s) {
        s = s.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) s = s.substring(9, s.length() - 3);
        if (s.indexOf('&') >= 0) {
            StringBuilder o = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                int e = c == '&' ? s.indexOf(';', i) : -1;
                if (e > i && e - i <= 9) {
                    String n = s.substring(i + 1, e);
                    String r = n.equals("amp") ? "&" : n.equals("lt") ? "<" : n.equals("gt") ? ">" : n.equals("quot") ? "\"" : n.equals("apos") ? "'" : n.equals("nbsp") ? " " : null;
                    if (r == null && n.startsWith("#")) {
                        try {
                            r = new String(Character.toChars(n.startsWith("#x") || n.startsWith("#X") ? Integer.parseInt(n.substring(2), 16) : Integer.parseInt(n.substring(1))));
                        } catch (Exception ignored) {
                        }
                    }
                    if (r != null) {
                        o.append(r);
                        i = e;
                        continue;
                    }
                }
                o.append(c);
            }
            s = o.toString();
        }
        return s.replace('\u3000', ' ').replaceAll("\\s+", " ").trim();
    }

    /** 內文類的欄位：一則裡這幾個欄位各自最多留 FIELD 個字，超過的跳過不留。 */
    private static final String[] HEAVY = {"description", "content:encoded", "summary", "content"};
    private static final int FIELD = 12_000, KEEP = 400_000, READ = 8_000_000;
    /**
     * 摘要最多留幾個字。新聞頁右邊那一塊在 149 上實際量過（標題一行、沒有圖、沒有時間作者，字最多的情況）：
     * 中文 371 字、英文 841、越南文 805、泰文 842、緬甸文 778、寮文 923、印地文 920、高棉文 1059；整篇都是最窄的字母（il.）是 1573。
     * 所以留 1600 就一定排得滿。原始內容夾著標籤，要湊出 1600 字，絕大多數來源讀一萬二千字以內就夠（FIELD）。
     */
    private static final int TEXT = 1600;

    /**
     * 邊讀邊瘦身：內文欄位讀滿 FIELD 個字就不再留，一直跳到那個欄位的結束標籤再接著留——後面的日期、分類、配圖和下一則都還讀得到。
     * 沒有這一步的時候是「整份只讀前 40 萬字」，我們的島一則內文就四十幾萬字，連第一則都讀不完；內文太長的來源解析也慢。
     * 留下來的最多 KEEP 個字，總共最多讀 READ 個字就斷線（林業保育署一次給三十幾 MB）。
     */
    static String slim(java.io.Reader rd) throws java.io.IOException {
        StringBuilder sb = new StringBuilder(), name = new StringBuilder();
        char[] buf = new char[8192];
        String field = null;            // 現在在哪個內文欄位裡（null＝不在）
        int start = 0, n;               // 這個欄位從 sb 的哪裡開始
        boolean skip = false, tag = false;
        long total = 0;
        while (sb.length() < KEEP && total < READ && (n = rd.read(buf)) > 0) {
            total += n;
            for (int i = 0; i < n; i++) {
                char ch = buf[i];
                if (tag) {                              // 正在收標籤的名字（「<」後面到空白或「>」為止）
                    if (ch == '>' || ch == ' ' || ch == '\n' || ch == '\t' || ch == '\r' || name.length() > 20) {
                        tag = false;
                        String t = name.toString();
                        if (field == null) {
                            for (String h : HEAVY) {
                                if (t.equals(h)) {
                                    field = h;
                                    start = sb.length();
                                }
                            }
                        } else if (t.length() == field.length() + 1 && t.charAt(0) == '/' && t.endsWith(field)) {
                            if (skip) {                 // 跳過的那一段補上結尾，讓這一則還是完整的
                                int cd = sb.indexOf("<![CDATA[", start);
                                if (cd >= 0 && cd < start + 300 && sb.indexOf("]]>", cd) < 0) sb.append("]]>");
                                sb.append("</").append(field);
                            }
                            field = null;
                            skip = false;
                        }
                    } else name.append(ch);
                } else if (ch == '<') {
                    tag = true;
                    name.setLength(0);
                }
                if (!skip) {
                    sb.append(ch);
                    if (field != null && sb.length() - start > FIELD && !tag) skip = true;
                }
            }
        }
        return sb.toString();
    }

    /** 抓一份 RSS（經過 slim() 瘦身）。 */
    static String get(String address) throws Exception {
        return get(address, "Mozilla/5.0", 20000);
    }

    static String get(Src s) throws Exception {
        return get(s.url, s.ua, s.timeout);
    }

    private static String get(String address, String ua, int timeout) throws Exception {
        HttpURLConnection c = Net.open(address);
        c.setConnectTimeout(10000);
        c.setReadTimeout(timeout);
        c.setRequestProperty("User-Agent", ua);
        try (InputStream in = c.getInputStream()) {
            return slim(new InputStreamReader(in, "UTF-8"));
        } finally {
            c.disconnect();
        }
    }

    /** 除錯：抓一輪，把結果寫進 logcat。 */
    static void dump(Context ctx) {
        new Thread(() -> {
            Zh.load(ctx);
            for (int i = 0; i < SRC.length; i++) {
                try {
                    for (Item it : parse(i, get(SRC[i]), PER))
                        android.util.Log.i("SnellNews", SRC[i].country + "・" + SRC[i].name + "（" + SRC[i].kind + "）" + it.title + " | img=" + (it.img.isEmpty() ? "-" : "y") + " | " + (it.text.length() > 40 ? it.text.substring(0, 40) : it.text).replace('\n', '/'));
                } catch (Throwable e) {
                    android.util.Log.i("SnellNews", SRC[i].name + " 失敗：" + e);
                }
            }
            android.util.Log.i("SnellNews", "s2t 測試：" + Zh.s2t("头发理发以后皇后公里这里干净干部面条方面重复恢复日历历史关系联系台风台湾标准批准冲突汇率词汇计划旅游游泳收获尽管钟表杂志周一制造老板关于并且云端其余什么范围采访战斗占领建筑愿意杰出克里姆林宫合并"));
            android.util.Log.i("SnellNews", "done");
        }, "news-dump").start();
    }
}
