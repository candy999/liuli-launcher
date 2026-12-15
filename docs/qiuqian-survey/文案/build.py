# -*- coding: utf-8 -*-
"""文案檢查與轉檔。
  python -I build.py check <廟名> [起序 迄序]   檢查 <廟名>.txt（或 <廟名>.partN.txt 合起來）是否齊全
  python -I build.py inputs                    產生 輸入/<廟名>.txt（籤號、標題、本文）
  python -I build.py assets                    把寫好的廟轉成 app/src/main/assets/qq_<key>.json，並在 qiuqian.json 標上 x
"""
import io, json, re, sys, os, glob
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..'))
ASSETS = os.path.join(ROOT, 'app', 'src', 'main', 'assets')
# 廟名（籤詩本文.json 的鍵）→ (qiuqian.json 的 n, 資料檔代號, 「向…說」的稱呼)
T = {
 '嘉義城隍廟': ('嘉義城隍廟', 'cycht', '城隍爺'),
 '鹿港天后宮': ('鹿港天后宮', 'lukang', '媽祖'),
 '中壢仁海宮': ('中壢仁海宮', 'renhai', '媽祖'),
 '新竹都城隍廟': ('新竹都城隍廟', 'hcch', '城隍爺'),
 '五甲龍成宮': ('五甲龍成宮', 'longcheng', '媽祖'),
 '艋舺青山宮': ('艋舺青山宮', 'qingshan', '青山王'),
 '壽山巖觀音寺': ('壽山巖觀音寺', 'shoushan', '觀音佛祖'),
 '新竹香山財神廟': ('新竹香山財神廟', 'xiangshan', '財神爺'),
 '屏東慈鳳宮': ('屏東慈鳳宮', 'cifeng', '媽祖'),
 '台東天后宮': ('台東天后宮', 'taitung', '媽祖'),
 '桃園慈護宮': ('桃園慈護宮', 'cihu', '媽祖'),
 '大舍甲大壽宮': ('大舍甲大壽宮', 'dashou', '媽祖'),
 '臺南大天后宮': ('臺南大天后宮', 'tainan', '媽祖'),
 '礁溪協天廟': ('礁溪協天廟', 'jiaoxi', '關聖帝君'),
 '日月潭文武廟': ('日月潭文武廟', 'wenwu', '關聖帝君'),
 '日月潭文武廟-月老': ('日月潭文武廟・月老', 'yuelao', '月老'),
 '高雄南興宮': ('高雄南興宮', 'nanxing', '保生大帝'),
 '北港朝天宮': ('北港朝天宮', 'beigang', '媽祖'),
 '新港奉天宮': ('新港奉天宮', 'xingang', '媽祖'),
 '台北指南宮': ('台北指南宮', 'zhinan', '仙公'),
 '潭水亭觀音媽廟': ('潭水亭觀音媽廟', 'tanshui', '觀音媽'),
 '高雄意誠堂關帝廟': ('高雄意誠堂關帝廟', 'yicheng', '恩主公'),
 '笨港口港口宮': ('笨港口港口宮', 'gangkou', '媽祖'),
 '恆春高山巖福德宮': ('恆春高山巖福德宮', 'gaoshan', '土地公'),
 '鳳山鎮南宮仙公廟': ('鳳山鎮南宮仙公廟', 'zhennan', '仙公'),
 '路竹天后宮': ('路竹天后宮', 'luzhu', '媽祖'),
 '東港鎮海宮': ('東港鎮海宮', 'zhenhai', '七王爺'),
 '東港東隆宮': ('東港東隆宮', 'donglong', '溫王爺'),
 '高雄三鳳宮': ('高雄三鳳宮', 'sanfeng', '太子爺'),
 '芬園寶藏寺': ('芬園寶藏寺', 'baozang', '觀音佛祖'),
 '台中元保宮': ('台中元保宮', 'yuanbao', '保生大帝'),
 '台東東海龍門天聖宮': ('台東東海龍門天聖宮', 'tiansheng', '媽祖'),
 '鳳山天公廟': ('鳳山天公廟', 'tiangong', '天公'),
 '埔里寶湖宮天地堂': ('埔里寶湖宮天地堂', 'dimu', '地母娘娘'),
}
KEYS = ['心情', '籤說', '工作', '錢', '感情', '家人', '身心', '善念', '祈求']
HEAD = {'心情': '你現在的心情', '籤說': '這支籤說的', '工作': '工作', '錢': '錢', '感情': '感情', '家人': '家人', '身心': '身心', '善念': '願望與善念'}
P = json.load(io.open(os.path.join(HERE, '..', '籤詩本文.json'), encoding='utf-8'))
Q = json.load(io.open(os.path.join(ASSETS, 'qiuqian.json'), encoding='utf-8'))
def first(name):
    return [t for t in Q if t['n'] == T[name][0]][0].get('f', 1)
def lines(p):
    n = len(p)
    if n % 4 == 0 and n // 4 in (5, 7): k = n // 4
    elif n % 7 == 0: k = 7
    elif n % 5 == 0: k = 5
    else: return [p]
    return [p[i:i + k] for i in range(0, n, k)]
def poem(name, e):
    """要顯示在 App 的四句本文。調查時標了「待核對」的：能確定的就修好，不完整的寧可不顯示（回傳空的）。"""
    t = e['本文']
    if e.get('待核對'):
        if name == '壽山巖觀音寺' and t.startswith('屬土利在四季四方三六九十二月'): t = t[14:]      # 前面黏到五行欄位
        elif name == '桃園慈護宮' and e['序'] == 1: t = '六十甲子如一枝未來求問神先知' + t          # 前兩句被放在標題欄
        else: return []
    if len(t) not in (20, 28): return [] if e.get('待核對') else lines(t)
    return lines(t)
def parse(name):
    fs = sorted(glob.glob(os.path.join(HERE, name + '.part*.txt'))) or [os.path.join(HERE, name + '.txt')]
    out, cur, errs = {}, None, []
    for f in fs:
        if not os.path.exists(f): errs.append('沒有檔案 ' + f); continue
        for ln, l in enumerate(io.open(f, encoding='utf-8'), 1):
            l = l.strip().lstrip('﻿')
            m = re.match(r'#(\d+)\|(.*)$', l)
            if m:
                cur = {'g': m.group(2).strip(), 's': {}}; n = int(m.group(1))
                if n in out: errs.append('籤號重複 %d' % n)
                out[n] = cur; continue
            if not l or l.startswith('#'): continue
            if '：' not in l or cur is None: errs.append('%s:%d 看不懂：%s' % (os.path.basename(f), ln, l[:30])); continue
            k, v = l.split('：', 1)
            if k not in KEYS: errs.append('%s:%d 沒有這一節：%s' % (os.path.basename(f), ln, k)); continue
            cur['s'][k] = v.strip()
    return out, errs
def check(name, a=None, b=None):
    out, errs = parse(name); f0 = first(name); src = P[name]
    a = a or 1; b = b or len(src)
    for seq in range(a, b + 1):
        n = f0 + seq - 1
        if n not in out: errs.append('缺 #%d（%s）' % (n, src[seq - 1]['標題'])); continue
        s = out[n]['s']
        for k in KEYS:
            if k not in s: errs.append('#%d 缺「%s」' % (n, k))
            elif not (12 <= len(s[k]) <= 75): errs.append('#%d「%s」%d 字（要 12～75）' % (n, k, len(s[k])))
        tot = sum(len(v) for v in s.values())
        if not (250 <= tot <= 400) and len(s) == 9: errs.append('#%d 全篇 %d 字（要 250～400）' % (n, tot))
    for n in out:
        if not (f0 <= n < f0 + len(src)): errs.append('多出 #%d' % n)
    return out, errs
if __name__ == '__main__':
    cmd = sys.argv[1]
    if cmd == 'inputs':
        for name in T:
            f0 = first(name)
            with io.open(os.path.join(HERE, '輸入', name + '.txt'), 'w', encoding='utf-8', newline='\n') as f:
                f.write('# %s 的籤詩本文。每行：#籤號|廟方標題|四句本文（以／分句）。籤號就是文案檔裡 # 後面要寫的數字。\n' % name)
                for i, e in enumerate(P[name]):
                    f.write('#%d|%s|%s%s\n' % (f0 + i, e['標題'], '／'.join(lines(e['本文'])), '　（本文待核對，可能不全）' if e.get('待核對') else ''))
        print('ok')
    elif cmd == 'check':
        name = sys.argv[2]; a = int(sys.argv[3]) if len(sys.argv) > 3 else None; b = int(sys.argv[4]) if len(sys.argv) > 4 else None
        out, errs = check(name, a, b)
        print('\n'.join(errs[:60]) if errs else 'OK %s：%d 支' % (name, len(out)))
        sys.exit(1 if errs else 0)
    elif cmd == 'assets':
        done = []
        for name, (qn, key, who) in T.items():
            if not (glob.glob(os.path.join(HERE, name + '.part*.txt')) or os.path.exists(os.path.join(HERE, name + '.txt'))): continue
            out, errs = check(name)
            if errs: print('略過 %s：%d 個問題，例 %s' % (name, len(errs), errs[0])); continue
            f0 = first(name); o = {}
            for i, e in enumerate(P[name]):
                n = f0 + i; c = out[n]
                o[str(n)] = {'g': c['g'], 'p': poem(name, e), 's': [[HEAD.get(k, '向' + who + '說'), c['s'][k]] for k in KEYS]}
            io.open(os.path.join(ASSETS, 'qq_%s.json' % key), 'w', encoding='utf-8', newline='\n').write(json.dumps(o, ensure_ascii=False, separators=(',', ':')))
            [t for t in Q if t['n'] == qn][0]['x'] = key; done.append(name)
        s = json.dumps(Q, ensure_ascii=False, separators=(',', ':'))
        io.open(os.path.join(ASSETS, 'qiuqian.json'), 'w', encoding='utf-8', newline='\n').write(s)
        print('完成 %d 間：%s' % (len(done), '、'.join(done)))
