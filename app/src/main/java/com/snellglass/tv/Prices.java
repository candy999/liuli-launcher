package com.snellglass.tv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 物價：蔬菜、水果的批發價（農業部開放資料，全台各批發市場；均價用交易量加權，另外記下當天最貴和最便宜的市場），
 * 毛豬、雞、鴨、牛、羊的產地或拍賣價（中央畜產會），魚蝦的批發價（漁業署，台北市場），雞蛋產地價（農業部開放資料）。
 *
 * 每個來源一天只抓到「有新的一天」為止；每天的價格都存在電視裡，走勢圖從這裡讀，不會為了畫圖去連續打對方的主機。
 * 當天還沒公布（或休市）就停在最近一個有交易的日子，畫面上寫明是哪一天。
 */
final class Prices {
    static final int VEG = 0, FRUIT = 1, MEAT = 2;
    /** RICE＝店裡賣的白米（列在「米」那一頁）；RICE_UP＝同一種米的上游：糧商批發的白米、農民賣的稻穀，只畫在明細裡。 */
    static final int RICE = 3, RICE_UP = 4;
    /** 來源欄位的字尾、分頁上的名字。 */
    static final String[] RICE_KEYS = {"japt", "tsait", "sangt", "glutrt", "glutlt"};
    private static final int KEEP = 760;            // 每樣留大約兩年

    static final class Item {
        final String key, name, unit, why;
        final int group;
        final String[] codes;          // 來源那邊的代碼或品名；蔬果同一樣東西有幾個品種時全部併在一起加權
        int[] day = new int[0];        // 台北時間的日序（1970/1/1 起第幾天），舊到新
        float[] val = new float[0];
        /** 蔬果才有：那一天各市場裡最低和最高的均價（沒有就是 0）；loMkt／hiMkt／markets 是最新那一天的。 */
        float[] lo = new float[0], hi = new float[0];
        String variety = "", loMkt = "", hiMkt = "";
        int markets;

        Item(int group, String key, String name, String unit, String why, String... codes) {
            this.group = group;
            this.key = key;
            this.name = name;
            this.unit = unit;
            this.why = why;
            this.codes = codes;
        }

        void put(int d, float v) {
            put(d, v, 0f, 0f);
        }

        synchronized void put(int d, float v, float l, float h) {
            if (v <= 0f) return;
            int n = day.length, i = n;
            while (i > 0 && day[i - 1] >= d) i--;
            if (i < n && day[i] == d) {
                val[i] = v;
                lo[i] = l;
                hi[i] = h;
                return;
            }
            int[] nd = new int[n + 1];
            float[][] src = {val, lo, hi}, dst = {new float[n + 1], new float[n + 1], new float[n + 1]};
            final float[] ins = {v, l, h};
            System.arraycopy(day, 0, nd, 0, i);
            nd[i] = d;
            System.arraycopy(day, i, nd, i + 1, n - i);
            for (int k = 0; k < 3; k++) {
                System.arraycopy(src[k], 0, dst[k], 0, i);
                dst[k][i] = ins[k];
                System.arraycopy(src[k], i, dst[k], i + 1, n - i);
            }
            if (nd.length > KEEP) {
                nd = java.util.Arrays.copyOfRange(nd, nd.length - KEEP, nd.length);
                for (int k = 0; k < 3; k++) dst[k] = java.util.Arrays.copyOfRange(dst[k], dst[k].length - KEEP, dst[k].length);
            }
            day = nd;
            val = dst[0];
            lo = dst[1];
            hi = dst[2];
        }

        synchronized int lastDay() { return day.length == 0 ? 0 : day[day.length - 1]; }
        synchronized float last() { return val.length == 0 ? -1f : val[val.length - 1]; }
        synchronized float prev() { return val.length < 2 ? -1f : val[val.length - 2]; }

        /** 最近 days 天（0＝全部）的價格，舊到新。 */
        synchronized float[] span(int days) {
            if (day.length == 0) return new float[0];
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            return java.util.Arrays.copyOfRange(val, from, val.length);
        }

        /** 和 span(days) 對齊的各市場最低（which＝0）或最高（1）；這段期間有任何一天沒有就回 null。 */
        synchronized float[] spanRange(int days, int which) {
            if (day.length == 0) return null;
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            float[] o = java.util.Arrays.copyOfRange(which == 0 ? lo : hi, from, day.length);
            for (float f : o) if (f <= 0f) return null;
            return o;
        }

        /** 拿掉這一天（之前存過、現在判定不該算的）。 */
        synchronized void drop(int d) {
            int i = java.util.Arrays.binarySearch(day, d), n = day.length;
            if (i < 0) return;
            int[] nd = new int[n - 1];
            System.arraycopy(day, 0, nd, 0, i);
            System.arraycopy(day, i + 1, nd, i, n - 1 - i);
            float[][] src = {val, lo, hi}, dst = new float[3][n - 1];
            for (int k = 0; k < 3; k++) {
                System.arraycopy(src[k], 0, dst[k], 0, i);
                System.arraycopy(src[k], i + 1, dst[k], i, n - 1 - i);
            }
            day = nd;
            val = dst[0];
            lo = dst[1];
            hi = dst[2];
        }

        /** 這一天的價格；沒有就是 0。 */
        synchronized float at(int d) {
            int i = java.util.Arrays.binarySearch(day, d);
            return i < 0 ? 0f : val[i];
        }

        /** 別的東西在「我的 span(days) 那幾天」的價格，一點對一點；那天沒有的填 NaN。全部都沒有回 null。 */
        float[] alignedTo(Item ref, int days) {
            int[] dd;
            synchronized (ref) {
                if (ref.day.length == 0) return null;
                int from = 0, cut = ref.day[ref.day.length - 1] - days;
                if (days > 0) while (from < ref.day.length - 1 && ref.day[from] <= cut) from++;
                dd = java.util.Arrays.copyOfRange(ref.day, from, ref.day.length);
            }
            float[] o = new float[dd.length];
            int got = 0;
            for (int i = 0; i < dd.length; i++) {
                float v = at(dd[i]);
                o[i] = v > 0f ? v : Float.NaN;
                if (v > 0f) got++;
            }
            return got >= 2 ? o : null;
        }

        /** span(days) 每一點是哪一天（「12/9」）。 */
        synchronized String[] spanDays(int days) {
            if (day.length == 0) return new String[0];
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            String[] o = new String[day.length - from];
            for (int i = from; i < day.length; i++) o[i - from] = md(day[i]);
            return o;
        }

        synchronized int firstDay(int days) {
            if (day.length == 0) return 0;
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            return day[from];
        }

        /** 和前一個交易日比的漲跌（%）；沒得比回 0。 */
        float pct() {
            float a = last(), b = prev();
            return a > 0f && b > 0f ? (a - b) / b * 100f : 0f;
        }
    }

    private static final String KG = "元／公斤";
    /** 蔬果用台斤（600 公克）：菜市場和超市都是這樣標的。來源給的是每公斤，存進來之前先換算。 */
    private static final String JIN = "元／台斤";
    private static final float PER_JIN = 0.6f;
    final Item[] items = {
            // ---- 蔬菜
            new Item(VEG, "cabbage", "高麗菜", JIN, "用量最大的蔬菜，颱風豪雨後漲得最兇，也最常上新聞；看它就知道整體菜價的方向。", "LA1", "LA2"),
            new Item(VEG, "pakchoi", "小白菜", JIN, "生長期只有三四週，豪雨後幾天內價格就反映，是最靈敏的指標。", "LB2", "LB1"),
            new Item(VEG, "qingjiang", "青江菜", JIN, "自助餐和便當最常用的葉菜，跟小白菜一樣反應快。", "LD1"),
            new Item(VEG, "kangkong", "空心菜", JIN, "夏天的主力葉菜，颱風季波動大。", "LF2", "LF1"),
            new Item(VEG, "spinach", "菠菜", JIN, "冬天盛產、夏天量少價高，季節差很明顯。", "LH1"),
            new Item(VEG, "fushan", "大陸妹", JIN, "福山萵苣，行情表上叫「本島圓葉」；火鍋、便當、燙青菜都用它，雨後容易爛，價格跳動大。", "LI3"),
            new Item(VEG, "lettuce", "A菜", JIN, "本島尖葉萵苣；小吃店燙青菜常用，雨後容易爛。", "LI4"),
            new Item(VEG, "cauli", "花椰菜", JIN, "冬夏價差大，夏天多靠高冷地和進口。", "FB1", "FB2"),
            new Item(VEG, "tomato", "牛番茄", JIN, "全年都有，寒流和雨季都會影響產量。", "FJ3"),
            new Item(VEG, "cucumber", "小黃瓜", JIN, "對天氣很敏感，漲跌都快。", "FD1"),
            new Item(VEG, "loofah", "絲瓜", JIN, "夏天的代表瓜類，颱風後常常缺貨。", "FF1"),
            new Item(VEG, "eggplant", "茄子", JIN, "全年供應，風災後恢復得慢。", "FI2", "FI1"),
            new Item(VEG, "radish", "白蘿蔔", JIN, "冬天盛產，夏天價高。", "SA3"),
            new Item(VEG, "carrot", "紅蘿蔔", JIN, "耐儲存、價格穩定，當作對照：它沒動而葉菜在漲，就是天氣造成的。", "SB2"),
            new Item(VEG, "onion", "洋蔥", JIN, "耐儲存、走勢平緩，也是對照基準；本產和進口交替供應。", "SD1", "SD9"),
            new Item(VEG, "scallion", "青蔥", JIN, "波動最劇烈的品項之一，颱風後可以漲好幾倍。", "SE2", "SE6"),
            new Item(VEG, "coriander", "香菜", JIN, "量小、價格彈性最大，缺貨時每公斤可以破千。", "LP1"),
            new Item(VEG, "napa", "大白菜", JIN, "火鍋和泡菜的主角，冬天盛產便宜，夏天靠高冷地。", "LC1", "LC3"),
            new Item(VEG, "corn", "玉米", JIN, "全年都有，甜玉米和糯玉米都算；交易量在蔬菜裡排前三。", "FY6", "FY5", "FY8"),
            new Item(VEG, "broccoli", "青花菜", JIN, "綠色的花椰菜；冬天盛產，夏天量少價高。", "FR1"),
            new Item(VEG, "swpleaf", "地瓜葉", JIN, "耐熱耐雨、全年便宜；颱風後其他葉菜大漲時，它是最常被推薦的替代菜。", "LO1"),
            new Item(VEG, "swpotato", "地瓜", JIN, "耐儲存、價格平穩，當作根莖類的對照。", "SO3", "SO1"),
            new Item(VEG, "pumpkin", "南瓜", JIN, "耐放，全年供應，價格變動慢。", "FT5", "FT11", "FT2", "FT7"),
            new Item(VEG, "bitter", "苦瓜", JIN, "夏天盛產，冬天量少，季節差明顯。", "FG1", "FG2", "FG4"),
            new Item(VEG, "pepper", "青椒", JIN, "便當和快炒常用，對低溫和大雨都敏感。", "FK5"),
            new Item(VEG, "bean", "四季豆", JIN, "單價高、漲跌幅度大，颱風後常常翻倍。", "FN1", "FN2", "FN3"),
            new Item(VEG, "bigcuke", "大黃瓜", JIN, "煮湯和涼拌用的大條黃瓜，跟小黃瓜一樣看天氣。", "FC1"),
            new Item(VEG, "potato", "馬鈴薯", JIN, "本產和進口交替，耐儲存，走勢平緩。", "SC1", "SC9"),
            new Item(VEG, "garlic", "蒜頭", JIN, "一年收一次、放整年，價格看當年收成和進口量。", "SG5", "SG7"),
            new Item(VEG, "ginger", "老薑", JIN, "冬天進補需求高；一年一收，缺貨時漲很久。", "SP1"),
            new Item(VEG, "celery", "芹菜", JIN, "小吃和湯的配料，冬天便宜、夏天貴。", "LG2", "LG1"),
            new Item(VEG, "bamboo", "竹筍", JIN, "夏天是綠竹筍和麻竹筍的季節，冬天換成冬筍；非產季沒有交易。", "SH2", "SH1", "SH5", "SH4", "SH3"),
            new Item(VEG, "kingoyster", "杏鮑菇", JIN, "室內栽培，不受天氣影響；菜價大漲時用來對照。", "MJ1"),
            new Item(VEG, "youmai", "油麥菜", JIN, "萵苣類裡交易量最大的一種，全年都有，便宜。", "LI5"),
            new Item(VEG, "iceberg", "美生菜", JIN, "生菜沙拉和漢堡用的結球萵苣，冬天本產、夏天靠進口。", "LI2", "LI92"),
            new Item(VEG, "romaine", "蘿蔓", JIN, "沙拉用的長葉萵苣。", "LI6", "LI96"),
            new Item(VEG, "mustard", "芥菜", JIN, "過年的長年菜就是它，年前需求最高。", "LJ3"),
            new Item(VEG, "gourd", "蒲瓜", JIN, "也叫瓠瓜、蒲仔，夏天的家常瓜類。", "FH3", "FH1", "FH2", "FH4"),
            new Item(VEG, "sprout", "豆芽菜", JIN, "室內孵的，不看天氣，全年最便宜的菜之一。", "SX1", "SX2"),
            new Item(VEG, "rape", "油菜", JIN, "生長快的葉菜，跟小白菜一樣雨後反應快。", "LN1"),
            new Item(VEG, "wintermelon", "冬瓜", JIN, "夏天盛產，耐放。", "FE1"),
            new Item(VEG, "kale", "芥藍", JIN, "冬天盛產的葉菜。", "LK2", "LK3"),
            new Item(VEG, "amaranth", "莧菜", JIN, "夏天耐熱的葉菜。", "LM2", "LM1"),
            new Item(VEG, "taro", "芋頭", JIN, "秋冬是產季，中秋和火鍋季需求高。", "SJ2"),
            new Item(VEG, "chili", "辣椒", JIN, "量小價高，雨季容易缺。", "FV1", "FV4"),
            new Item(VEG, "watershoot", "筊白筍", JIN, "也叫美人腿，春秋兩季盛產，單價高。", "SQ1"),
            new Item(VEG, "chayote", "龍鬚菜", JIN, "佛手瓜的嫩梢，耐雨，全年都有。", "FU2"),
            new Item(VEG, "chive", "韭菜", JIN, "水餃和快炒常用，單價偏高。", "SF4", "SF1"),
            new Item(VEG, "crowndaisy", "茼蒿", JIN, "冬天火鍋限定，天氣一熱就沒有了。", "LL1"),
            new Item(VEG, "yam", "山藥", JIN, "秋冬收成，耐放。", "SU2", "SU21"),
            new Item(VEG, "longbean", "長豆", JIN, "也叫菜豆，夏天的豆類。", "FM2", "FM1"),
            new Item(VEG, "kohlrabi", "大頭菜", JIN, "也叫結頭菜，冬天盛產很便宜。", "SW1"),
            new Item(VEG, "sweetpea", "甜豆", JIN, "冬春才有，單價高。", "FL6"),
            new Item(VEG, "enoki", "金針菇", JIN, "室內栽培，火鍋季需求高。", "ME1", "ME2"),
            new Item(VEG, "shiitake", "香菇", JIN, "新鮮香菇；年節前需求高。", "MD1"),
            new Item(VEG, "basil", "九層塔", JIN, "量小，怕冷，冬天貴。", "LP2"),
            new Item(VEG, "okra", "秋葵", JIN, "夏天的蔬菜。", "FA1"),
            new Item(VEG, "asparagus", "蘆筍", JIN, "本產在春夏，其他時候靠進口，單價最高的蔬菜之一。", "SV2", "SV92"),
            // ---- 水果
            new Item(FRUIT, "banana", "香蕉", JIN, "全年供應，價格大起大落有名。", "A1"),
            new Item(FRUIT, "guava", "芭樂", JIN, "全年供應、價格平穩，當作水果的對照基準。", "P1"),
            new Item(FRUIT, "pineapple", "鳳梨", JIN, "春夏盛產，產期前後價差大。", "B2"),
            new Item(FRUIT, "papaya", "木瓜", JIN, "全年供應，風災後減產明顯。", "I1"),
            new Item(FRUIT, "watermelon", "西瓜", JIN, "夏天的代表，受雨量影響大。", "T1", "T5"),
            new Item(FRUIT, "mango", "愛文芒果", JIN, "夏天限定，產期短、價格變化快；非產季沒有交易。", "R1"),
            new Item(FRUIT, "orange", "柳丁", JIN, "冬天的代表，盛產期常常崩盤。", "E1"),
            new Item(FRUIT, "ponkan", "椪柑", JIN, "冬天的代表，年節前需求高。", "C1"),
            new Item(FRUIT, "lemon", "檸檬", JIN, "夏天貴、冬天便宜，季節循環很明顯。", "F1", "F5"),
            new Item(FRUIT, "waxapple", "蓮霧", JIN, "冬春的高價水果，寒害和雨害都會反映。", "Q1"),
            // ---- 蛋、肉、水產
            new Item(FRUIT, "apple", "蘋果", JIN, "幾乎都是進口的富士，全年都有；價格看匯率和進口量。", "X69", "X59"),
            new Item(FRUIT, "dragon", "火龍果", JIN, "夏秋盛產，紅肉和白肉都算。", "812", "811"),
            new Item(FRUIT, "pear", "水梨", JIN, "夏天到秋天依序是寶島梨、豐水、新興，中秋前需求最高。", "O10", "O4", "O5", "OW", "O3"),
            new Item(FRUIT, "cherrytomato", "小番茄", JIN, "冬春盛產，聖女和玉女最常見。", "72", "74"),
            new Item(FRUIT, "grape", "巨峰葡萄", JIN, "一年兩收，夏果和冬果。", "S1"),
            new Item(FRUIT, "muskmelon", "哈密瓜", JIN, "網紋洋香瓜，全年都有。", "W1", "W2"),
            new Item(FRUIT, "tankan", "桶柑", JIN, "過年前後的柑橘，拜拜用得多。", "D1"),
            new Item(FRUIT, "jujube", "蜜棗", JIN, "冬天限定，過年前後是高峰；非產季沒有交易。", "22"),
            new Item(FRUIT, "passion", "百香果", JIN, "夏秋盛產。", "51"),
            new Item(FRUIT, "avocado", "酪梨", JIN, "本產在夏秋，其他時候是進口。", "G3", "G39"),
            new Item(FRUIT, "persimmon", "柿子", JIN, "秋冬才有，甜柿和紅柿都算。", "Z4", "Z1"),
            new Item(FRUIT, "melon", "香瓜", JIN, "美濃瓜，春夏盛產。", "V1", "V2"),
            new Item(FRUIT, "murcott", "茂谷柑", JIN, "過年後接著桶柑上市。", "C2"),
            new Item(FRUIT, "peach", "水蜜桃", JIN, "夏天才有，產期短。", "Y1", "Y3"),
            new Item(FRUIT, "kiwi", "奇異果", JIN, "多半是進口的。", "G49", "G4"),
            new Item(FRUIT, "pomelo", "文旦", JIN, "中秋節前上市，產期很集中；非產季沒有交易。", "H1", "H2", "H3"),
            new Item(FRUIT, "longan", "龍眼", JIN, "夏天限定。", "K3", "K2"),
            new Item(FRUIT, "sugarapple", "釋迦", JIN, "秋冬盛產，大目釋迦和鳳梨釋迦都算。", "31", "32"),
            new Item(FRUIT, "lychee", "荔枝", JIN, "五到七月，產期不到兩個月；玉荷包先、黑葉後。", "J1", "J2"),
            new Item(FRUIT, "strawberry", "草莓", JIN, "冬春限定，單價最高的水果之一。", "45"),
            new Item(FRUIT, "plum", "李子", JIN, "春夏才有。", "N3", "N0", "N4"),
            new Item(FRUIT, "cherry", "櫻桃", JIN, "全部是進口的，夏天美國、冬天智利。", "839"),
            // ---- 米（農業部糧價：20 個縣市每天各報一個價，取平均）
            new Item(RICE, "rice_japt", "蓬萊米", JIN, "平常吃的白米（稉米），壽司米也是這一類。", "pt_1japt"),
            new Item(RICE, "rice_tsait", "在來米", JIN, "硬秈米，黏性低；蘿蔔糕、碗粿、米苔目、米粉用它。", "pt_1tsait"),
            new Item(RICE, "rice_sangt", "軟秈米", JIN, "長粒的秈米，但口感接近蓬萊米；報價的縣市比較少。", "pt_1sangt"),
            new Item(RICE, "rice_glutrt", "圓糯米", JIN, "湯圓、麻糬、年糕、甜米糕、釀酒用它；冬至和過年前需求最高。", "pt_1glutrt"),
            new Item(RICE, "rice_glutlt", "長糯米", JIN, "粽子、油飯、米糕、飯糰用它；端午節前需求最高。", "pt_1glutlt"),
            new Item(RICE_UP, "rice_japt_w", "蓬萊米批發", JIN, "", "pt_2japt"),
            new Item(RICE_UP, "rice_tsait_w", "在來米批發", JIN, "", "pt_2tsait"),
            new Item(RICE_UP, "rice_sangt_w", "軟秈米批發", JIN, "", "pt_2sangt"),
            new Item(RICE_UP, "rice_glutrt_w", "圓糯米批發", JIN, "", "pt_2glutrt"),
            new Item(RICE_UP, "rice_glutlt_w", "長糯米批發", JIN, "", "pt_2glutlt"),
            new Item(RICE_UP, "rice_japt_p", "蓬萊稻穀", JIN, "", "pt_4japt"),
            new Item(RICE_UP, "rice_tsait_p", "在來稻穀", JIN, "", "pt_4tsait"),
            new Item(RICE_UP, "rice_sangt_p", "軟秈稻穀", JIN, "", "pt_4sangt"),
            new Item(RICE_UP, "rice_glutrt_p", "圓糯稻穀", JIN, "", "pt_4glutrt"),
            new Item(RICE_UP, "rice_glutlt_p", "長糯稻穀", JIN, "", "pt_4glutlt"),
            new Item(MEAT, "egg", "雞蛋", "元／台斤", "最貼近日常的物價指標；禽流感、飼料、天氣熱都會影響，缺蛋時最先反映。這是產地價。", "雞蛋"),
            new Item(MEAT, "pig", "毛豬", KG, "國人吃最多的肉。這是全臺肉品市場的拍賣均價（活體），疫情、節日前後、飼料成本都會反映。", "毛豬"),
            new Item(MEAT, "broiler", "白肉雞", KG, "便當、速食、炸雞的原料，是外食成本的基準。台北市家禽批發市場的價格（活體）。", "白肉雞總貨"),
            new Item(MEAT, "native", "土雞", KG, "年節和進補需求明顯，冬至到過年前會漲。台北市家禽批發市場的價格（活體）。", "土雞總貨"),
            new Item(MEAT, "duck", "白毛鴨", KG, "薑母鴨、烤鴨的原料，冬天需求高。高雄鳳山市場的價格（活體）。", "白毛鴨"),
            new Item(MEAT, "cattle", "肉牛", KG, "國產溫體牛量少，主要看趨勢。閹公牛的產地價（活體），一週一筆。", "閹公牛"),
            new Item(MEAT, "goat", "肉羊", KG, "冬天進補是旺季，季節循環清楚。閹公羊的拍賣價（活體）。", "閹公羊"),
            new Item(MEAT, "tilapia", "吳郭魚", KG, "最平價的國產魚，寒流時養殖池容易有損失。台北魚市的批發價。", "1011"),
            new Item(MEAT, "milkfish", "虱目魚", KG, "南部養殖的代表，怕冷，寒害後價格會動。台北魚市的批發價。", "1041"),
            new Item(MEAT, "shrimp", "白蝦", KG, "餐廳和火鍋常用，養殖受天氣和病害影響。台北魚市的批發價。", "4015"),
            new Item(MEAT, "bass", "金目鱸", KG, "常見的養殖魚，當作一般魚價的參考。台北魚市的批發價。", "1071"),
    };

    volatile int seq;
    /** 抓過至少一輪了（不管有沒有成功）。 */
    volatile boolean tried;
    private File dir;
    private boolean loaded;
    private long moaAt, naifAt, fishAt, eggAt, riceAt;        // 上次「抓成功」的時間（System.currentTimeMillis）
    private long moaTry, naifTry, fishTry, eggTry, riceTry;    // 上次嘗試的時間
    /** 蔬果行情已經問到哪一天（那天有沒有交易都算問過）。 */
    private int moaDone;

    static int today() {
        return (int) ((System.currentTimeMillis() + 8 * 3600_000L) / 86400_000L);
    }

    /** 日序 → 「12/9」。 */
    static String md(int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+8"));
        c.setTimeInMillis(d * 86400_000L);
        return (c.get(java.util.Calendar.MONTH) + 1) + "/" + c.get(java.util.Calendar.DAY_OF_MONTH);
    }

    private static int dayOf(int y, int m, int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
        c.clear();
        c.set(y, m - 1, d);
        return (int) (c.getTimeInMillis() / 86400_000L);
    }

    /** 只有月日的日期：取不超過明天的最近那一年。 */
    private static int dayOf(int m, int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+8"));
        int y = c.get(java.util.Calendar.YEAR), t = today(), x = dayOf(y, m, d);
        return x > t + 1 ? dayOf(y - 1, m, d) : x;
    }

    private static String roc(int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
        c.setTimeInMillis(d * 86400_000L);
        return String.format(java.util.Locale.US, "%03d/%02d/%02d", c.get(java.util.Calendar.YEAR) - 1911, c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    Item find(String key) {
        for (Item it : items) if (it.key.equals(key)) return it;
        return null;
    }

    /** 這一組裡最新的那一天。 */
    int lastDay(int group) {
        int d = 0;
        for (Item it : items) if (it.group == group) d = Math.max(d, it.lastDay());
        return d;
    }

    // ---------------------------------------------------------------- 存檔

    /**
     * 存檔一樣東西一行：代號|品種|最低的市場|最高的市場|幾個市場|日序:價[:最低:最高],…
     * 蔬果從「台北一市場」改成「全台加權」時換了檔名：舊檔裡的蔬果是另一種口徑，不能接在一起，只把蛋肉水產讀進來。
     */
    private void load() {
        loaded = true;
        dir = Life.dir;
        try {
            if (dir == null) return;
            File f = new File(dir, "prices4.txt");
            final boolean old = !f.exists();
            if (old) f = new File(dir, "prices.txt");
            if (!f.exists()) return;
            byte[] b = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int n = 0, k;
                while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            }
            for (String ln : new String(b, "UTF-8").split("\n")) {
                String[] p = ln.split("\\|", -1);
                if ("#".equals(p[0])) {
                    if (!old && p.length > 1) moaAt = Long.parseLong(p[1]);
                    if (p.length > 4) {
                        naifAt = Long.parseLong(p[2]);
                        fishAt = Long.parseLong(p[3]);
                        eggAt = Long.parseLong(p[4]);
                    }
                    if (!old && p.length > 5) moaDone = Integer.parseInt(p[5]);
                    if (!old && p.length > 6) riceAt = Long.parseLong(p[6]);
                    continue;
                }
                Item it = p.length == (old ? 3 : 6) ? find(p[0]) : null;
                String data = p[p.length - 1];
                if (it == null || data.isEmpty() || (old && it.group != MEAT)) continue;
                String[] q = data.split(",");
                int[] d = new int[q.length];
                float[] v = new float[q.length], lo = new float[q.length], hi = new float[q.length];
                for (int i = 0; i < q.length; i++) {
                    String[] c = q[i].split(":");
                    d[i] = Integer.parseInt(c[0]);
                    v[i] = Float.parseFloat(c[1]);
                    if (c.length >= 4) {
                        lo[i] = Float.parseFloat(c[2]);
                        hi[i] = Float.parseFloat(c[3]);
                    }
                }
                synchronized (it) {
                    it.day = d;
                    it.val = v;
                    it.lo = lo;
                    it.hi = hi;
                    it.variety = p[1];
                    if (!old) {
                        it.loMkt = p[2];
                        it.hiMkt = p[3];
                        it.markets = Integer.parseInt(p[4]);
                    }
                }
            }
            seq++;
        } catch (Throwable ignored) {
        }
    }

    private void save() {
        try {
            if (dir == null) return;
            StringBuilder sb = new StringBuilder("#|").append(moaAt).append('|').append(naifAt).append('|').append(fishAt).append('|').append(eggAt).append('|').append(moaDone).append('|').append(riceAt);
            for (Item it : items) synchronized (it) {
                if (it.day.length == 0) continue;
                sb.append('\n').append(it.key).append('|').append(it.variety).append('|').append(it.loMkt).append('|').append(it.hiMkt).append('|').append(it.markets).append('|');
                for (int i = 0; i < it.day.length; i++) {
                    sb.append(i > 0 ? "," : "").append(it.day[i]).append(':').append(it.val[i]);
                    if (it.hi[i] > 0f) sb.append(':').append(it.lo[i]).append(':').append(it.hi[i]);
                }
            }
            File tmp = new File(dir, "prices4.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
            tmp.renameTo(new File(dir, "prices4.txt"));
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 排程

    /** 這個來源現在該不該抓：已經有今天的就不抓；成功過 6 小時內不抓；失敗 30 分鐘後再試。 */
    private static boolean due(int lastDay, long okAt, long tryAt) {
        long now = System.currentTimeMillis();
        if (lastDay >= today()) return false;
        if (now - okAt < 6 * 3600_000L) return false;
        return now - tryAt > 30 * 60_000L;
    }

    /** 生活通的資料執行緒每一輪叫一次；一次最多只跑一個來源。回傳有沒有新資料。 */
    boolean step() {
        if (!loaded) load();
        long now = System.currentTimeMillis();
        boolean did = false, ok = false;
        try {
            if (due(moaDone, moaAt, moaTry)) {
                moaTry = now;
                did = true;
                int r = moa();
                ok = r != 0;
                if (r > 0) moaAt = now;          // 補到今天了：過幾個小時再來看今天的出來沒
                else if (r < 0) moaTry = 0;      // 還有舊的日子沒補完：下一輪接著補
            } else if (due(find("pig").lastDay(), naifAt, naifTry)) {
                naifTry = now;
                did = true;
                if (ok = naif()) naifAt = now;
            } else if (due(find("tilapia").lastDay(), fishAt, fishTry)) {
                fishTry = now;
                did = true;
                if (ok = fish()) fishAt = now;
            } else if (due(find("egg").lastDay(), eggAt, eggTry)) {
                eggTry = now;
                did = true;
                if (ok = egg()) eggAt = now;
            } else if (due(find("rice_japt").lastDay(), riceAt, riceTry)) {
                riceTry = now;
                did = true;
                if (ok = rice()) riceAt = now;
            }
        } catch (Throwable ignored) {
        }
        if (did) {
            tried = true;
            if (ok) save();
            seq++;
        }
        return did;
    }

    // ---------------------------------------------------------------- 抓資料

    private static String read(HttpURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 6_000_000) throw new java.io.IOException("too big");
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(10000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) LiuliLauncher");
        return c;
    }

    private static String post(String url, String body, String cookie) throws Exception {
        HttpURLConnection c = open(url);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("Referer", url);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.getBytes("UTF-8"));
        }
        if (c.getResponseCode() != 200) {
            c.disconnect();
            throw new java.io.IOException("http " + c.getResponseCode());
        }
        return read(c);
    }

    private static final Pattern TR = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TD = Pattern.compile("<t[dh][^>]*>(.*?)</t[dh]>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** 把 HTML 裡每一列表格拆成一格一格的文字。 */
    private static ArrayList<String[]> rows(String html) {
        ArrayList<String[]> out = new ArrayList<>();
        Matcher m = TR.matcher(html);
        while (m.find()) {
            ArrayList<String> c = new ArrayList<>();
            Matcher d = TD.matcher(m.group(1));
            while (d.find()) c.add(d.group(1).replaceAll("<[^>]+>|&nbsp;", "").replaceAll("\\s+", " ").trim());
            if (!c.isEmpty()) out.add(c.toArray(new String[0]));
        }
        return out;
    }

    private static float num(String s) {
        try {
            return Float.parseFloat(s.replace(",", "").trim());
        } catch (Throwable e) {
            return -1f;
        }
    }

    private static String hidden(String html, String id) {
        Matcher m = Pattern.compile("id=\"" + id + "\" value=\"([^\"]*)\"").matcher(html);
        return m.find() ? m.group(1) : "";
    }

    private static void add(StringBuilder sb, String k, String v) throws Exception {
        if (sb.length() > 0) sb.append('&');
        sb.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v, "UTF-8"));
    }

    /**
     * 農業部開放資料的「農產品交易行情」：一次問一天、全台所有市場、所有品項（約三千筆），從上次問到的隔天（最多往回 30 天）往今天補，
     * 一輪最多問 6 天。回傳：1＝補到今天了，-1＝有進度但還沒補完，0＝連不上。
     */
    private int moa() {
        int t = today(), from = Math.max(moaDone + 1, t - 30), n = 0;
        for (int d = from; d <= t && n < 6; d++, n++) {
            try {
                if (n > 0) Thread.sleep(1200);
                if (!moaDay(d) && d == t) return 1;      // 今天的還沒公布：前面都補完了
                moaDone = d;
            } catch (Throwable e) {
                return n > 0 ? -1 : 0;
            }
        }
        return moaDone >= t ? 1 : -1;
    }

    /** 抓一天。這一天沒有任何蔬果交易（休市或還沒公布）回 false；連不上或格式不對丟例外。 */
    private boolean moaDay(int d) throws Exception {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
        c.setTimeInMillis(d * 86400_000L);
        String roc = String.format(java.util.Locale.US, "%03d.%02d.%02d", c.get(java.util.Calendar.YEAR) - 1911, c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
        org.json.JSONArray a = new org.json.JSONArray(read(open("https://data.moa.gov.tw/Service/OpenData/FromM/FarmTransData.aspx?StartDate=" + roc + "&EndDate=" + roc + "&$top=20000")));
        // 品種代號 → 各市場的 {均價, 交易量}
        HashMap<String, ArrayList<Object[]>> by = new HashMap<>();
        for (int i = 0; i < a.length(); i++) {
            org.json.JSONObject o = a.getJSONObject(i);
            String type = o.optString("種類代碼");
            double price = o.optDouble("平均價", 0), vol = o.optDouble("交易量", 0);
            if (!(type.equals("N04") || type.equals("N05")) || !(price > 0) || !(vol > 0)) continue;
            String k = type + o.optString("作物代號").trim();
            ArrayList<Object[]> l = by.get(k);
            if (l == null) by.put(k, l = new ArrayList<>());
            l.add(new Object[]{o.optString("市場名稱").trim(), (float) price, (float) vol, o.optString("作物名稱").trim()});
        }
        if (by.isEmpty()) return false;
        for (Item it : items) {
            if (it.group == MEAT) continue;
            // 同一樣東西有幾個品種：全部併在一起照交易量加權（每天只取量最大的那種的話，品種一換價格就跳，看起來像漲跌）。
            // 先併成「一個市場一筆」，顯示的品種名用當天量最大的那一種。
            java.util.LinkedHashMap<String, float[]> mk2 = new java.util.LinkedHashMap<>();   // 市場 → {金額, 量}
            String topName = "";
            float bestVol = 0f, topVol = 0f;
            for (String code : it.codes) {
                ArrayList<Object[]> l = by.get((it.group == VEG ? "N04" : "N05") + code);
                if (l == null) continue;
                float v = 0f;
                for (Object[] r : l) {
                    float[] m = mk2.get((String) r[0]);
                    if (m == null) mk2.put((String) r[0], m = new float[2]);
                    m[0] += (Float) r[1] * (Float) r[2];
                    m[1] += (Float) r[2];
                    v += (Float) r[2];
                }
                bestVol += v;
                if (v > topVol) {
                    topVol = v;
                    topName = (String) l.get(0)[3];
                }
            }
            if (mk2.isEmpty()) continue;
            float sum = 0f, lo = Float.MAX_VALUE, hi = 0f;
            String loM = "", hiM = "";
            int mk = 0;
            for (java.util.Map.Entry<String, float[]> e : mk2.entrySet()) {
                float v = e.getValue()[1], p = e.getValue()[0] / v;
                sum += e.getValue()[0];
                // 量太少的市場（不到全台的 0.5%）只有幾箱，價格常常很離譜：算進均價，但不拿來當最高最低
                if (v < bestVol * 0.005f && mk2.size() > 1) continue;
                mk++;
                if (p < lo) {
                    lo = p;
                    loM = e.getKey();
                }
                if (p > hi) {
                    hi = p;
                    hiM = e.getKey();
                }
            }
            float avg = sum / bestVol * PER_JIN;
            lo *= PER_JIN;
            hi *= PER_JIN;
            if (mk == 0) lo = hi = avg;
            it.put(d, Math.round(avg * 10f) / 10f, Math.round(lo * 10f) / 10f, Math.round(hi * 10f) / 10f);
            if (d >= it.lastDay()) synchronized (it) {
                String nm = topName;
                int dash = nm.indexOf('-');
                it.variety = dash < 0 ? "" : nm.substring(dash + 1).trim();
                it.loMkt = loM;
                it.hiMkt = hiM;
                it.markets = mk;
            }
        }
        return true;
    }

    /** 中央畜產會的行情總覽頁：一頁就有毛豬（最近五天）、肉牛（每週）、羊、雞鴨。各列自己帶日期，舊的那幾列不收。 */
    private boolean naif() {
        try {
            String html = read(open("https://ppg.naif.org.tw/naif/MarketInformation/Reference/reference.aspx"));
            int sect = 0, t = today(), pd = 0, got = 0;
            String pm = "";
            Pattern md = Pattern.compile("(\\d{1,2})/(\\d{1,2})"), ymd = Pattern.compile("(\\d{4})/(\\d{1,2})/(\\d{1,2})");
            for (String[] c : rows(html)) {
                String h = c[0];
                if (c.length == 5 && "日期".equals(h) && c[1].contains("成交頭數")) { sect = 1; continue; }
                if (c.length == 5 && "市場".equals(h)) { sect = 0; continue; }
                if (c.length == 3 && h.contains("週起始日")) { sect = 2; continue; }
                if (c.length == 5 && "日期".equals(h) && "品項".equals(c[2])) { sect = 3; continue; }
                if (c.length == 5 && "日期".equals(h) && "產品".equals(c[2])) { sect = 4; continue; }
                Matcher m;
                if (sect == 1 && c.length == 5 && (m = md.matcher(h)).matches()) {
                    find("pig").put(dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))), num(c[3]));
                    got++;
                } else if (sect == 2 && c.length == 3 && (m = ymd.matcher(h)).matches()) {
                    if (c[1].equals("閹公牛")) find("cattle").put(dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))), num(c[2]));
                } else if (sect == 3 && c.length == 5 && (m = md.matcher(h)).matches()) {
                    int d = dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                    Item g = find("goat");
                    if (c[2].equals("閹公羊") && d > g.lastDay() && d > t - 14) g.put(d, num(c[4]));
                } else if (sect == 4) {
                    String prod, price;
                    if (c.length == 5 && (m = md.matcher(h)).matches()) {
                        pd = dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                        pm = c[1];
                        prod = c[2];
                        price = c[4];
                    } else if (c.length == 3) {
                        prod = c[0];
                        price = c[2];
                    } else continue;
                    if (pd < t - 7 || pd > t + 1) continue;             // 這一列的日期不對（例如停在去年底）：不收
                    if (pm.contains("台北") && prod.equals("白肉雞總貨")) find("broiler").put(pd, num(price));
                    else if (pm.contains("台北") && prod.equals("土雞總貨")) find("native").put(pd, num(price));
                    else if (prod.startsWith("白毛鴨")) find("duck").put(pd, num(price));
                }
            }
            return got > 0;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 漁業署的魚市場行情（台北）：今天沒有就往前找，最多四天。 */
    private boolean fish() {
        try {
            int t = today(), have = find("tilapia").lastDay();
            for (int d = t; d > Math.max(have, t - 4); d--) {
                java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
                c.setTimeInMillis(d * 86400_000L);
                int y = c.get(java.util.Calendar.YEAR) - 1911, mo = c.get(java.util.Calendar.MONTH) + 1, dd = c.get(java.util.Calendar.DAY_OF_MONTH);
                String html = post("https://efish.fa.gov.tw/efish/statistics/daysinglemarketmultifish.htm",
                        "calendarType=tw&year=" + y + "&month=" + mo + "&day=" + dd + "&dateStr=" + y + "." + mo + "." + dd + "&mid=F109&numbers=999&orderby=w", null);
                int got = 0;
                for (String[] r : rows(html)) {
                    if (r.length < 8) continue;
                    for (Item it : items) if (it.group == MEAT && it.codes[0].equals(r[0])) {
                        float p = num(r[7]);
                        if (p > 0f) {
                            it.put(d, p);
                            got++;
                        }
                    }
                }
                if (got > 0) return true;
                Thread.sleep(1500);
            }
            return true;            // 這幾天都沒有交易（休市）也算問過了
        } catch (Throwable e) {
            return false;
        }
    }

    /** 雞蛋產地價：農業部開放資料。這台主機常常整台連不上，連不上就留著上次的。 */
    /**
     * 農業部的糧價：20 個縣市每天各一筆，五種米各有三個價——白米零售（元／公斤）、白米躉售和稻穀（元／百公斤）。
     * 一次拿最近 35 天，各縣市有報價的取平均，全部換成元／台斤；零售和批發另外記下最貴和最便宜的縣市。
     */
    private boolean rice() {
        try {
            org.json.JSONArray a = new org.json.JSONArray(read(open("https://data.moa.gov.tw/Service/OpenData/FromM/RicepriceData.aspx?$top=700")));
            // 日序 → 那一天的各縣市
            java.util.TreeMap<Integer, ArrayList<org.json.JSONObject>> by = new java.util.TreeMap<>();
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String[] p = o.optString("pt_date_day").trim().split("[^0-9]+");
                if (p.length < 3) continue;
                int d = dayOf(Integer.parseInt(p[0]) + 1911, Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                ArrayList<org.json.JSONObject> l = by.get(d);
                if (l == null) by.put(d, l = new ArrayList<>());
                l.add(o);
            }
            int got = 0;
            for (Item it : items) {
                if (it.group != RICE && it.group != RICE_UP) continue;
                final String f = it.codes[0];
                final float k = f.startsWith("pt_1") ? PER_JIN : PER_JIN / 100f;
                // 當天還沒報齊的日子（例如今天只有一半的縣市）先不算：縣市組合不一樣，平均會假跳動。稻穀本來就只有少數縣市有，不管。
                int full = 0;
                if (!f.startsWith("pt_4")) for (ArrayList<org.json.JSONObject> l : by.values()) {
                    int n = 0;
                    for (org.json.JSONObject o : l) if (o.optDouble(f, 0) > 0) n++;
                    full = Math.max(full, n);
                }
                for (java.util.Map.Entry<Integer, ArrayList<org.json.JSONObject>> e : by.entrySet()) {
                    int n = 0;
                    for (org.json.JSONObject o : e.getValue()) if (o.optDouble(f, 0) > 0) n++;
                    if (n < full * 0.8f) it.drop(e.getKey());          // 之前存過、現在看來沒報齊的
                }
                for (java.util.Map.Entry<Integer, ArrayList<org.json.JSONObject>> e : by.entrySet()) {
                    float sum = 0f, lo = Float.MAX_VALUE, hi = 0f;
                    String loM = "", hiM = "";
                    int n = 0;
                    for (org.json.JSONObject o : e.getValue()) {
                        float v = (float) o.optDouble(f, 0) * k;
                        if (!(v > 0f)) continue;
                        sum += v;
                        n++;
                        if (v < lo) {
                            lo = v;
                            loM = o.optString("name").trim();
                        }
                        if (v > hi) {
                            hi = v;
                            hiM = o.optString("name").trim();
                        }
                    }
                    if (n == 0 || n < full * 0.8f) continue;
                    it.put(e.getKey(), Math.round(sum / n * 10f) / 10f, Math.round(lo * 10f) / 10f, Math.round(hi * 10f) / 10f);
                    got++;
                    if (e.getKey() >= it.lastDay()) synchronized (it) {
                        it.loMkt = loM;
                        it.hiMkt = hiM;
                        it.markets = n;
                    }
                }
            }
            return got > 0;
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean egg() {
        try {
            org.json.JSONArray a = new org.json.JSONArray(Feeds.get("https://data.moa.gov.tw/Service/OpenData/FromM/PoultryTransBoiledChickenData.aspx?$top=40"));
            int got = 0;
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String date = "", price = "";
                for (java.util.Iterator<String> k = o.keys(); k.hasNext(); ) {
                    String key = k.next();
                    if (key.contains("日期")) date = o.optString(key);
                    else if (key.contains("雞蛋") && key.contains("產地")) price = o.optString(key);
                }
                String[] p = date.trim().split("[^0-9]+");
                if (p.length < 3) continue;
                int y = Integer.parseInt(p[0]);
                float v = num(price);
                if (v <= 0f) continue;
                find("egg").put(dayOf(y < 1911 ? y + 1911 : y, Integer.parseInt(p[1]), Integer.parseInt(p[2])), v);
                got++;
            }
            return got > 0;
        } catch (Throwable e) {
            return false;
        }
    }
}
