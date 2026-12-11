package com.example.search.phase4;

import com.example.search.model.WebTree;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ============================================================================
 * 【Phase 4】LCS 相關詞推薦（課堂動態規劃核心演算法）
 * ============================================================================
 * 從排名前 10 名的不同網站標題中，找出「很多網站標題都有出現、但使用者沒輸入」的連續詞彙：
 *   1. 前處理：全形轉半形、轉小寫，把空白與標點換成分隔符號「｜」。
 *   2. 移除原查詢字：用 LCS 找出標題內長度 >= ceil(字詞長 × 2/3) 的段落並換成「｜」。
 *   3. 跨站配對：不同網站的標題兩兩跑 Longest Common Substring（長度 >= 2、不切斷英文單字）。
 *   4. 篩選排序：至少出現在 3 個不同網站標題中的詞，依「網站數多 → 詞較長」取前 N 名。
 */
public final class LcsSuggester {

    public static final int MAX_TITLES = 10;
    public static final int MIN_LENGTH = 2;
    public static final int MIN_SITES = 3;

    static final char SEP = '｜';

    private LcsSuggester() {}

    record Match(int aStart, int bStart, int length) {}

    public static List<String> suggest(String query, List<WebTree> rankedTrees, int maxRelated) {
        if (rankedTrees == null || rankedTrees.isEmpty() || maxRelated <= 0) {
            return List.of();
        }
        List<String> titles = new ArrayList<>();
        List<String> hosts = new ArrayList<>();
        for (WebTree tree : rankedTrees) {
            if (titles.size() >= MAX_TITLES) break;
            if (tree == null || tree.getRoot() == null || tree.getRoot().getPage() == null) continue;
            titles.add(tree.getRoot().getPage().title());
            hosts.add(extractHost(tree.getRoot().getPage().url()));
        }
        return suggest(query, titles, hosts, maxRelated);
    }

    public static List<String> suggest(String query, List<String> titles, List<String> hosts, int maxRelated) {
        if (titles == null || hosts == null || titles.size() != hosts.size() || maxRelated <= 0) {
            return List.of();
        }

        // Step 1：切出使用者查詢的每個字詞
        List<String> words = new ArrayList<>();
        for (String w : normalize(query).split(String.valueOf(SEP))) {
            if (!w.isEmpty()) words.add(w);
        }
        String queryJoined = String.join("", words);

        // Step 2：從每個標題中刪除使用者原本輸入的查詢詞
        List<String> cleaned = new ArrayList<>();
        for (String t : titles) {
            cleaned.add(removeQuery(normalize(t), words));
        }

        // Step 3：不同網站的標題兩兩計算最長共同子字串（LCS）
        Set<String> candidates = new LinkedHashSet<>();
        for (int i = 0; i < cleaned.size(); i++) {
            for (int j = i + 1; j < cleaned.size(); j++) {
                if (hosts.get(i).equals(hosts.get(j))) continue;
                String a = cleaned.get(i);
                String b = cleaned.get(j);
                Match m = lcs(a, b);
                if (m.length() < MIN_LENGTH) continue;
                if (cutsWord(a, m.aStart(), m.length()) || cutsWord(b, m.bStart(), m.length())) continue;
                candidates.add(a.substring(m.aStart(), m.aStart() + m.length()));
            }
        }

        // Step 4：統計每個候選詞出現在幾個不同網站，留下 >= MIN_SITES 個網站的詞並排序
        Map<String, Integer> siteCount = new LinkedHashMap<>();
        for (String term : candidates) {
            if (queryJoined.contains(term)) continue;
            Set<String> sites = new HashSet<>();
            for (int i = 0; i < cleaned.size(); i++) {
                if (cleaned.get(i).contains(term)) {
                    sites.add(hosts.get(i));
                }
            }
            if (sites.size() >= MIN_SITES) {
                siteCount.put(term, sites.size());
            }
        }

        List<String> terms = new ArrayList<>(siteCount.keySet());
        terms.sort((x, y) -> siteCount.get(y).equals(siteCount.get(x))
                ? Integer.compare(y.length(), x.length())
                : Integer.compare(siteCount.get(y), siteCount.get(x)));
        return terms.size() > maxRelated ? List.copyOf(terms.subList(0, maxRelated)) : terms;
    }

    /** 動態規劃（DP）：計算兩個字串不跨分隔符號的最長共同子字串 */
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

    static int threshold(String word) {
        return (word.length() * 2 + 2) / 3;
    }

    static String removeQuery(String title, List<String> words) {
        StringBuilder sb = new StringBuilder(title);
        for (String w : words) {
            int need = threshold(w);
            while (true) {
                Match m = lcs(w, sb.toString());
                if (m.length() == 0 || m.length() < need) break;
                for (int k = m.bStart(); k < m.bStart() + m.length(); k++) {
                    sb.setCharAt(k, SEP);
                }
            }
        }
        return sb.toString().replaceAll(SEP + "+", String.valueOf(SEP));
    }

    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '　') c = ' ';
            else if (c >= '！' && c <= '～') c = (char) (c - 0xFEE0);
            c = Character.toLowerCase(c);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != SEP) {
                sb.append(SEP);
            }
        }
        int n = sb.length();
        if (n > 0 && sb.charAt(n - 1) == SEP) sb.setLength(n - 1);
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    static String extractHost(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            String host = URI.create(url.trim()).getHost();
            if (host == null) return url.trim().toLowerCase(Locale.ROOT);
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.startsWith("www.") ? lower.substring(4) : lower;
        } catch (IllegalArgumentException e) {
            return url.trim().toLowerCase(Locale.ROOT);
        }
    }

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
