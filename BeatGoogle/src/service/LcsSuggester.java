package service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import model.WebPage;

/**
 * LCS 相關詞推薦（設計見 DESIGN.md 第 9 節）。
 *
 * 從排名前幾名的標題中，找出「很多標題都有、但使用者沒有輸入」的詞：
 * 1. 標題前處理：全形轉半形、轉小寫，空白與標點換成分隔符號
 * 2. 使用者輸入依空白切成字詞；字詞與標題的最長共同子字串長度 ≥ ⌈字詞長度 × 2/3⌉ 時，
 * 視為使用者輸入，從標題刪掉（換成分隔符號，不直接接起來）
 * 3. 不同網站的標題兩兩做 LCS，每對取一個至少 2 個字的共同詞
 * 4. 至少出現在 2 個不同網站的標題、且不是使用者輸入一部分的詞，依網站數取前 5 名
 */
public final class LcsSuggester {

    public static final int MAX_TITLES = 10; // 取前幾名的標題
    public static final int MAX_RELATED = 5; // 最多推薦幾個詞
    public static final int MIN_LENGTH = 2; // 推薦詞至少幾個字
    public static final int MIN_SITES = 3; // 至少出現在幾個不同網站的標題

    /** 分隔符號：DP 遇到一定算不相同 */
    static final char SEP = '｜';

    private LcsSuggester() {
    }

    /** 最長共同子字串的位置：a 從 aStart、b 從 bStart 開始，長度 length（length 為 0 表示沒有） */
    record Match(int aStart, int bStart, int length) {
    }

    /** 依排名結果推薦相關詞 */
    public static List<String> suggest(String query, List<WebPage> ranked) {
        List<String> titles = new ArrayList<>();
        List<String> hosts = new ArrayList<>();
        for (WebPage p : ranked) {
            if (titles.size() >= MAX_TITLES)
                break;
            titles.add(p.getName());
            hosts.add(SiteCrawler.host(p.getUrl()));
        }
        return suggest(query, titles, hosts);
    }

    /** titles 與 hosts 一一對應 */
    public static List<String> suggest(String query, List<String> titles, List<String> hosts) {
        // 1. 前處理；使用者輸入切成字詞
        List<String> words = new ArrayList<>();
        for (String w : normalize(query).split(String.valueOf(SEP))) {
            if (!w.isEmpty())
                words.add(w);
        }
        String queryJoined = String.join("", words);

        // 2. 刪掉標題中的使用者輸入（達到 2/3 門檻才刪）
        List<String> cleaned = new ArrayList<>();
        for (String t : titles)
            cleaned.add(removeQuery(normalize(t), words));

        // 3. 不同網站的標題兩兩做 LCS
        Set<String> candidates = new java.util.LinkedHashSet<>();
        for (int i = 0; i < cleaned.size(); i++) {
            for (int j = i + 1; j < cleaned.size(); j++) {
                if (hosts.get(i).equals(hosts.get(j)))
                    continue;
                String a = cleaned.get(i), b = cleaned.get(j);
                Match m = lcs(a, b);
                if (m.length() < MIN_LENGTH)
                    continue;
                if (cutsWord(a, m.aStart(), m.length()) || cutsWord(b, m.bStart(), m.length()))
                    continue;
                candidates.add(a.substring(m.aStart(), m.aStart() + m.length()));
            }
        }

        // 4. 計算每個詞出現在幾個不同網站的標題中，過濾後取前 5 名
        Map<String, Integer> siteCount = new LinkedHashMap<>();
        for (String term : candidates) {
            if (queryJoined.contains(term))
                continue; // 使用者輸入的一部分不推薦
            Set<String> sites = new HashSet<>();
            for (int i = 0; i < cleaned.size(); i++) {
                if (cleaned.get(i).contains(term))
                    sites.add(hosts.get(i));
            }
            if (sites.size() >= MIN_SITES)
                siteCount.put(term, sites.size());
        }
        List<String> terms = new ArrayList<>(siteCount.keySet());
        // 網站數多的優先；同數量時較長的優先；再相同維持出現順序
        terms.sort((x, y) -> siteCount.get(y).equals(siteCount.get(x))
                ? Integer.compare(y.length(), x.length())
                : Integer.compare(siteCount.get(y), siteCount.get(x)));
        return terms.size() > MAX_RELATED ? List.copyOf(terms.subList(0, MAX_RELATED)) : terms;
    }

    /**
     * 最長共同子字串（Longest Common Substring，必須連續）。
     * dp[i][j] = (a[i-1] == b[j-1] 且不是分隔符號) ? dp[i-1][j-1] + 1 : 0
     * 時間 O(|a| × |b|)；只保留上一列，空間 O(|b|)。
     */
    static Match lcs(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        int best = 0, aEnd = 0, bEnd = 0;
        for (int i = 1; i <= a.length(); i++) {
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= b.length(); j++) {
                if (ca != SEP && ca == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                    if (cur[j] > best) {
                        best = cur[j];
                        aEnd = i;
                        bEnd = j;
                    }
                } else {
                    cur[j] = 0;
                }
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return new Match(aEnd - best, bEnd - best, best);
    }

    // ---- 給測試用 ----
    public static String lcsTextForTest(String a, String b) {
        String x = normalize(a), y = normalize(b);
        Match m = lcs(x, y);
        return x.substring(m.aStart(), m.aStart() + m.length());
    }

    public static int thresholdForTest(String word) {
        return threshold(word);
    }

    public static String removeForTest(String title, String word) {
        return removeQuery(normalize(title), List.of(normalize(word)));
    }

    /** 刪除門檻：⌈字詞長度 × 2/3⌉ */
    static int threshold(String word) {
        return (word.length() * 2 + 2) / 3;
    }

    /** 把標題中達到門檻的使用者字詞刪掉（換成分隔符號），重複直到沒有為止 */
    static String removeQuery(String title, List<String> words) {
        StringBuilder sb = new StringBuilder(title);
        for (String w : words) {
            int need = threshold(w);
            while (true) {
                Match m = lcs(w, sb.toString());
                if (m.length() == 0 || m.length() < need)
                    break;
                for (int k = m.bStart(); k < m.bStart() + m.length(); k++)
                    sb.setCharAt(k, SEP);
            }
        }
        return sb.toString().replaceAll(SEP + "+", String.valueOf(SEP)); // 連續分隔符號合併成一個
    }

    /** 全形轉半形、轉小寫；空白、標點、符號換成分隔符號；連續分隔符號合併 */
    static String normalize(String s) {
        if (s == null)
            return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '　')
                c = ' ';
            else if (c >= '！' && c <= '～')
                c = (char) (c - 0xFEE0);
            c = Character.toLowerCase(c);
            boolean keep = Character.isLetterOrDigit(c);
            if (keep) {
                sb.append(c);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != SEP) {
                sb.append(SEP);
            }
        }
        int n = sb.length();
        if (n > 0 && sb.charAt(n - 1) == SEP)
            sb.setLength(n - 1);
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** 英文或數字詞被切在單字中間（例如 iphone 與 phone 湊出「phon」）時回傳 true */
    private static boolean cutsWord(String s, int start, int length) {
        int end = start + length;
        boolean leftCut = isAsciiAlnum(s.charAt(start)) && start > 0 && isAsciiAlnum(s.charAt(start - 1));
        boolean rightCut = isAsciiAlnum(s.charAt(end - 1)) && end < s.length() && isAsciiAlnum(s.charAt(end));
        return leftCut || rightCut;
    }

    private static boolean isAsciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }
}
