package model;

import java.io.IOException;
import java.util.List;
import service.WordCounter;
import util.Json;

/**
 * 04 WebPage ｜ 網頁分析核心
 * 一個實際網頁：保存網址與名稱，用 WordCounter 分析內容，再用 KeywordList 算出自身分數。
 */
public class WebPage {

    private final String url;
    private final String name;
    private final String snippet;
    private final WordCounter counter;
    private KeywordList keywords = new KeywordList();
    private double score;

    private int searchRank;     // 在原搜尋引擎中的名次（1 起算），同分時用來決定先後
    private String fetchError;  // 抓取失敗原因；null 表示成功或尚未抓取
    private boolean matchesQuery; // 是否提到使用者的搜尋字詞（只用於前端標示，不影響排序）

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
        KeywordList list = new KeywordList();
        for (Keyword k : keys) {
            int c = fallbackText == null ? counter.count(k.getName()) : WordCounter.countIn(fallbackText, k.getName());
            if (c > 0) {
                list.add(new Keyword(k.getName(), c, k.getWeight()));
            }
        }
        keywords = list;
        score = list.outputScore();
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
    public String getHtml() { return counter.getHtml(); }
    public KeywordList getKeywords() { return keywords; }

    public String getUrl() { return url; }
    public String getName() { return name; }
    public String getSnippet() { return snippet; }
    public int getSearchRank() { return searchRank; }
    public void setSearchRank(int searchRank) { this.searchRank = searchRank; }
    public boolean isFetched() { return counter.isLoaded(); }
    public String getFetchError() { return fetchError; }

    /** 轉成回傳給前端的 JSON 物件 */
    public String toJson(int rank) {
        StringBuilder sb = new StringBuilder()
                .append("{\"rank\":").append(rank)
                .append(",\"searchRank\":").append(searchRank)
                .append(",\"name\":").append(Json.quote(name))
                .append(",\"url\":").append(Json.quote(url))
                .append(",\"snippet\":").append(Json.quote(snippet))
                .append(",\"score\":").append(Json.number(score))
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
                    .append(",\"weight\":").append(Json.number(k.getWeight()))
                    .append(",\"score\":").append(Json.number(k.getScore()))
                    .append('}');
        }
        return sb.append("]}").toString();
    }

    @Override
    public String toString() {
        return name + " (" + url + ") score=" + score;
    }
}
