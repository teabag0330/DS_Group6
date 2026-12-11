package com.example.search.service;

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
 * LCS 相關詞推薦（整併自 BeatGoogle 的 LcsSuggester）：
 * 從排名前幾名的不同網站標題中，找出「跨站重複出現、但使用者未輸入」的連續詞彙：
 * 1. 全形轉半形、轉小寫，空白與標點換成分隔符號
 * 2. 使用者輸入依空白切詞；與標題的最長共同子字串 >= ceil(詞長 * 2/3) 時刪除（換成分隔符號）
 * 3. 不同網站的標題兩兩做 Longest Common Substring（不跨分隔符號、不截斷英文單字）
 * 4. 至少出現在 MIN_SITES 個不同網站、且非使用者輸入一部分的詞，依網站數與詞長排序取前 N 名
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
            if (titles.size() >= MAX_TITLES) {
                break;
            }
            if (tree == null || tree.getRoot() == null || tree.getRoot().getPage() == null) {
                continue;
            }
            titles.add(tree.getRoot().getPage().title());
            hosts.add(extractHost(tree.getRoot().getPage().url()));
        }
        return suggest(query, titles, hosts, maxRelated);
    }

    public static List<String> suggest(String query, List<String> titles, List<String> hosts, int maxRelated) {
        if (titles == null || hosts == null || titles.size() != hosts.size() || maxRelated <= 0) {
            return List.of();
        }

        List<String> words = new ArrayList<>();
        for (String w : normalize(query).split(String.valueOf(SEP))) {
            if (!w.isEmpty()) {
                words.add(w);
            }
        }
        String queryJoined = String.join("", words);

        List<String> cleaned = new ArrayList<>(titles.size());
        for (String t : titles) {
            cleaned.add(removeQuery(normalize(t), words));
        }

        Set<String> candidates = new LinkedHashSet<>();
        for (int i = 0; i < cleaned.size(); i++) {
            for (int j = i + 1; j < cleaned.size(); j++) {
                if (hosts.get(i).equals(hosts.get(j))) {
                    continue;
                }
                String a = cleaned.get(i);
                String b = cleaned.get(j);
                Match m = lcs(a, b);
                if (m.length() < MIN_LENGTH) {
                    continue;
                }
                if (cutsWord(a, m.aStart(), m.length()) || cutsWord(b, m.bStart(), m.length())) {
                    continue;
                }
                candidates.add(a.substring(m.aStart(), m.aStart() + m.length()));
            }
        }

        Map<String, Integer> siteCount = new LinkedHashMap<>();
        for (String term : candidates) {
            if (queryJoined.contains(term)) {
                continue;
            }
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

    static Match lcs(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        int best = 0;
        int aEnd = 0;
        int bEnd = 0;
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
                if (m.length() == 0 || m.length() < need) {
                    break;
                }
                for (int k = m.bStart(); k < m.bStart() + m.length(); k++) {
                    sb.setCharAt(k, SEP);
                }
            }
        }
        return sb.toString().replaceAll(SEP + "+", String.valueOf(SEP));
    }

    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '　') {
                c = ' ';
            } else if (c >= '！' && c <= '～') {
                c = (char) (c - 0xFEE0);
            }
            c = Character.toLowerCase(c);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != SEP) {
                sb.append(SEP);
            }
        }
        int n = sb.length();
        if (n > 0 && sb.charAt(n - 1) == SEP) {
            sb.setLength(n - 1);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    static String extractHost(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String host = URI.create(url.trim()).getHost();
            if (host == null) {
                return url.trim().toLowerCase(Locale.ROOT);
            }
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
