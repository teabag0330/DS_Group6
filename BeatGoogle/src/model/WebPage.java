package model;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import service.WordCounter;
import util.Json;

/**
 * 04 WebPage ｜ 網頁分析核心
 * 一個實際網頁：保存網址與名稱，用 WordCounter 分析內容，再用 KeywordList 算出自身分數。
 */
public class WebPage {

    /**
     * 使用者搜尋字詞的計分次數上限：最多為「預設關鍵字（正權重）出現總次數」的 5 倍（5 : 1）。
     * 超過的部分不再加權；網頁完全沒有預設關鍵字時，使用者搜尋字詞不加分。
     */
    public static final int QUERY_TO_DEFAULT_RATIO = 5;

    /**
     * 主題詞（例如「手機」，來自 search_terms*.txt）的計分次數上限：
     * 最多為「使用者搜尋字詞出現總次數」的 5 倍（1 : 5），但至少保留 TOPIC_MIN_COUNT 次。
     */
    public static final int TOPIC_TO_QUERY_RATIO = 5;
    public static final int TOPIC_MIN_COUNT = 5;

    /** 標題加權倍數：關鍵字在標題每出現 1 次，另外加「權重 × TITLE_MULTIPLIER」分（內文照常計分） */
    public static final double TITLE_MULTIPLIER = 3;

    /** 單頁抗灌水與抗營銷反超參數（來自 v1211 改進） */
    public static final int TITLE_COUNT_CAP = 2;
    public static final double MAX_KEYWORD_SCORE = 50.0;
    public static final double MAX_POSITIVE_SCORE = 250.0;
    public static final double MARKETING_DISCOUNT_STEP = 0.15;
    public static final double MIN_MARKETING_DISCOUNT = 0.20;

    private final String url;
    private final String name;
    private final String snippet;
    private final WordCounter counter;
    private KeywordList keywords = new KeywordList();
    private double score;

    private int searchRank;     // 在原搜尋引擎中的名次（1 起算），同分時用來決定先後
    private String fetchError;  // 抓取失敗原因；null 表示成功或尚未抓取
    private boolean matchesQuery; // 是否提到使用者的搜尋字詞（只用於前端標示，不影響排序）
    private Map<String, Integer> foundCounts = new HashMap<>(); // 被上限截掉的關鍵字：實際出現次數
    private Map<String, String> capTypes = new HashMap<>();      // 被截掉的原因："query"（搜尋字詞 5:1）或 "topic"（主題詞 1:5）
    private Map<String, Integer> titleCounts = new HashMap<>(); // 各關鍵字在標題出現的次數
    private double titleScore;  // 標題加權的分數
    private double marketingDiscount = 1.0; // 多個負向營銷詞同時出現時，正向純度折扣
    private boolean positiveCapped;         // 正向加總是否超過 MAX_POSITIVE_SCORE 而進入軟上限壓縮
    private WebNode tree;       // 子網頁樹（根節點就是自己）；null 表示沒有爬子網頁

    public WebPage(String url, String name, String snippet) {
        this(url, name, snippet, new WordCounter(url));
    }

    public WebPage(String url, String name, String snippet, WordCounter counter) {
        this.url = url;
        this.name = name;
        this.snippet = snippet == null ? "" : snippet;
        this.counter = counter;
    }

    /**
     * 依 keys 每個名稱計數、套用其權重，建立此網頁的 KeywordList，以 Σ(count × weight) 更新 score。
     * 網頁抓不到時，退而以搜尋結果的標題 + 摘要計分，避免整頁變 0 分。
     */
    public void calculateScore(List<Keyword> keys) {
        calculateScore(keys, List.of());
    }

    /**
     * 同上，但 queryTerms（使用者輸入的搜尋字詞）的計分次數受 5 : 1 上限限制：
     * 全部搜尋字詞合計最多計 QUERY_TO_DEFAULT_RATIO × 預設關鍵字出現總次數，依搜尋字詞順序分配，超過的不加權。
     */
    public void calculateScore(List<Keyword> keys, List<String> queryTerms) {
        calculateScore(keys, queryTerms, List.of());
    }

    /**
     * 同上，另外 topicTerms（主題詞，例如「手機」）合計最多計
     * max(TOPIC_MIN_COUNT, TOPIC_TO_QUERY_RATIO × 使用者搜尋字詞出現次數) 次，超過的不加權。
     * 使用者自己搜尋的詞即使也是主題詞，仍當作搜尋字詞處理。
     */
    public void calculateScore(List<Keyword> keys, List<String> queryTerms, List<String> topicTerms) {
        if (!counter.isLoaded()) {
            try {
                counter.load();
                fetchError = null;
            } catch (IOException e) {
                fetchError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fetchError = "已中斷";
            }
        }

        String fallbackText = counter.isLoaded() ? null : WordCounter.toPlainText(name + " " + snippet);
        java.util.Set<String> queryNames = new java.util.HashSet<>();
        for (String t : queryTerms) queryNames.add(t.toLowerCase(Locale.ROOT));
        java.util.Set<String> topicNames = new java.util.HashSet<>();
        for (String t : topicTerms) {
            String n = t.toLowerCase(Locale.ROOT);
            if (!queryNames.contains(n)) topicNames.add(n);
        }

        // 1. 先數每個關鍵字的出現次數，以及使用者搜尋字詞的總次數
        int[] counts = new int[keys.size()];
        int queryTotal = 0;
        for (int i = 0; i < keys.size(); i++) {
            Keyword k = keys.get(i);
            counts[i] = fallbackText == null ? counter.count(k.getName()) : WordCounter.countIn(fallbackText, k.getName());
            if (queryNames.contains(k.getName().toLowerCase(Locale.ROOT))) queryTotal += counts[i];
        }

        // 2. 主題詞（手機）最多計 max(5, 5 × 搜尋字詞次數)；正權重才限制
        int[] used = counts.clone();
        Map<String, Integer> found = new HashMap<>();
        Map<String, String> capType = new HashMap<>();
        long topicBudget = Math.max(TOPIC_MIN_COUNT, (long) TOPIC_TO_QUERY_RATIO * queryTotal);
        for (int i = 0; i < keys.size(); i++) {
            Keyword k = keys.get(i);
            if (counts[i] <= 0 || k.getWeight() <= 0 || !topicNames.contains(k.getName().toLowerCase(Locale.ROOT))) continue;
            used[i] = (int) Math.min(counts[i], topicBudget);
            topicBudget -= used[i];
            if (used[i] < counts[i]) {
                found.put(k.getName(), counts[i]);
                capType.put(k.getName(), "topic");
            }
        }

        // 3. 預設關鍵字（正權重，主題詞以限制後的次數計）的總次數
        int defaultTotal = 0;
        for (int i = 0; i < keys.size(); i++) {
            Keyword k = keys.get(i);
            if (!queryNames.contains(k.getName().toLowerCase(Locale.ROOT)) && k.getWeight() > 0) defaultTotal += used[i];
        }

        // 4. 使用者搜尋字詞最多計 5 × 預設關鍵字次數，超過的部分不加權；並套用單詞上限與抗營銷反超
        long budget = (long) QUERY_TO_DEFAULT_RATIO * defaultTotal;
        KeywordList list = new KeywordList();
        Map<String, Integer> inTitle = new HashMap<>();
        String titleText = WordCounter.toPlainText(name == null ? "" : name);
        double tScore = 0;
        double rawPositiveScore = 0;
        double negativeScore = 0;
        int negativeDistinctCount = 0;
        for (int i = 0; i < keys.size(); i++) {
            Keyword k = keys.get(i);
            int c = counts[i];

            // 標題：另外加權（不受 5 : 1 上限影響，但單關鍵字在標題最多計 TITLE_COUNT_CAP 次）
            int tc = Math.min(WordCounter.countIn(titleText, k.getName()), TITLE_COUNT_CAP);
            if (tc > 0) {
                inTitle.put(k.getName(), tc);
                if (c <= 0) list.add(new Keyword(k.getName(), 0, k.getWeight())); // 只出現在標題，也列出來
            }

            if (c <= 0 && tc <= 0) continue;

            int u = 0;
            if (c > 0) {
                u = used[i];
                if (queryNames.contains(k.getName().toLowerCase(Locale.ROOT))) {
                    u = (int) Math.min(c, budget);
                    budget -= u;
                    if (u < c) {
                        found.put(k.getName(), c);
                        capType.put(k.getName(), "query");
                    }
                }
                list.add(new Keyword(k.getName(), u, k.getWeight()));
            }

            double bodyScore = u * k.getWeight();
            double titleHitScore = tc * k.getWeight() * TITLE_MULTIPLIER;
            double kwTotal = Math.max(-MAX_KEYWORD_SCORE, Math.min(MAX_KEYWORD_SCORE, bodyScore + titleHitScore));

            if (tc > 0) {
                tScore += k.getWeight() > 0 ? Math.min(titleHitScore, Math.max(0.0, kwTotal)) : titleHitScore;
            }
            if (kwTotal > 0) {
                rawPositiveScore += kwTotal;
            } else if (kwTotal < 0) {
                negativeScore += kwTotal;
                negativeDistinctCount++;
            }
        }
        boolean cappedPos = rawPositiveScore > MAX_POSITIVE_SCORE;
        double effectivePositive = cappedPos
                ? MAX_POSITIVE_SCORE + 0.1 * (rawPositiveScore - MAX_POSITIVE_SCORE)
                : rawPositiveScore;
        double discount = negativeDistinctCount >= 2
                ? Math.max(MIN_MARKETING_DISCOUNT, 1.0 - MARKETING_DISCOUNT_STEP * negativeDistinctCount)
                : 1.0;

        keywords = list;
        foundCounts = found;
        capTypes = capType;
        titleCounts = inTitle;
        titleScore = tScore;
        marketingDiscount = discount;
        positiveCapped = cappedPos;
        score = effectivePositive * discount + negativeScore;
    }

    /** 計分後呼叫：網頁內容（或抓不到時的標題 + 摘要）是否出現任何一個搜尋字詞 */
    public void markQueryMatch(List<String> queryTerms) {
        matchesQuery = false;
        for (Keyword k : keywords.toList()) {
            for (String t : queryTerms) {
                if (k.getName().equalsIgnoreCase(t)) {
                    matchesQuery = true;
                    return;
                }
            }
        }
    }

    public boolean matchesQuery() { return matchesQuery; }
    public double getScore() { return score; }

    /** 排名用的總分：有子網頁樹時為根節點的 nodeScore（本頁 + 子網頁 × 1/100 + 孫網頁 × 1/1000），否則為本頁分數 */
    public double getTotalScore() { return tree == null ? score : tree.getNodeScore(); }
    public void setTree(WebNode tree) { this.tree = tree; }
    public WebNode getTree() { return tree; }
    public double getTitleScore() { return titleScore; }
    public double getMarketingDiscount() { return marketingDiscount; }
    public boolean isPositiveCapped() { return positiveCapped; }
    public int getTitleCount(String keyword) { return titleCounts.getOrDefault(keyword, 0); }
    public String getHtml() { return counter.getHtml(); }
    public KeywordList getKeywords() { return keywords; }

    public String getUrl() { return url; }
    public String getName() { return name; }
    public String getSnippet() { return snippet; }
    public int getSearchRank() { return searchRank; }
    public void setSearchRank(int searchRank) { this.searchRank = searchRank; }
    public boolean isFetched() { return counter.isLoaded(); }
    public String getFetchError() { return fetchError; }

    /** 子網頁樹轉成 JSON：[{name, url, score（本頁）, nodeScore（含其子網頁）, children:[…]}] */
    private static String childrenJson(WebNode node) {
        StringBuilder sb = new StringBuilder("[");
        List<WebNode> children = node.getChildren();
        for (int i = 0; i < children.size(); i++) {
            WebNode c = children.get(i);
            WebPage p = c.getWebPage();
            if (i > 0) sb.append(',');
            sb.append("{\"name\":").append(Json.quote(p.getName()))
                    .append(",\"url\":").append(Json.quote(p.getUrl()))
                    .append(",\"score\":").append(Json.number(p.getScore()))
                    .append(",\"nodeScore\":").append(Json.number(c.getNodeScore()))
                    .append(",\"children\":").append(childrenJson(c))
                    .append('}');
        }
        return sb.append(']').toString();
    }

    /** 轉成回傳給前端的 JSON 物件 */
    public String toJson(int rank) {
        StringBuilder sb = new StringBuilder()
                .append("{\"rank\":").append(rank)
                .append(",\"searchRank\":").append(searchRank)
                .append(",\"name\":").append(Json.quote(name))
                .append(",\"url\":").append(Json.quote(url))
                .append(",\"snippet\":").append(Json.quote(snippet))
                .append(",\"score\":").append(Json.number(score))
                .append(",\"titleScore\":").append(Json.number(titleScore))
                .append(",\"marketingDiscount\":").append(Json.number(marketingDiscount))
                .append(",\"positiveCapped\":").append(positiveCapped)
                .append(",\"totalScore\":").append(Json.number(getTotalScore()))
                .append(",\"children\":").append(tree == null ? "[]" : childrenJson(tree))
                .append(",\"matchesQuery\":").append(matchesQuery)
                .append(",\"fetched\":").append(isFetched())
                .append(",\"fetchError\":").append(Json.quote(fetchError))
                .append(",\"keywords\":[");
        List<Keyword> list = keywords.toList();
        for (int i = 0; i < list.size(); i++) {
            Keyword k = list.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"name\":").append(Json.quote(k.getName()))
                    .append(",\"count\":").append(k.getCount())
                    .append(",\"found\":").append(foundCounts.getOrDefault(k.getName(), k.getCount()))
                    .append(",\"capType\":").append(Json.quote(capTypes.get(k.getName())))
                    .append(",\"titleCount\":").append(titleCounts.getOrDefault(k.getName(), 0))
                    .append(",\"weight\":").append(Json.number(k.getWeight()))
                    .append(",\"score\":").append(Json.number(
                            k.getScore() + titleCounts.getOrDefault(k.getName(), 0) * k.getWeight() * TITLE_MULTIPLIER))
                    .append('}');
        }
        return sb.append("]}").toString();
    }

    @Override
    public String toString() {
        return name + " (" + url + ") score=" + score;
    }
}
