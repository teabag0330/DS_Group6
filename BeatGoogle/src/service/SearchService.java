package service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import model.Keyword;
import model.WebNode;
import model.WebPage;
import model.WebTree;

/**
 * 02 SearchService ｜ 主流程控制
 * 依序執行：搜尋候選 → 網頁計分 → Top-K 排名。
 */
public class SearchService {

    /** 使用者搜尋字詞自動當作關鍵字時的權重（keywords.txt 已有同名關鍵字時以 keywords.txt 為準） */
    public static final double QUERY_TERM_WEIGHT = 2;

    private final SearchEngine searchEngine;   // GoogleSearch 或 TavilySearch
    private final RankingService rankingService;
    private boolean crawlSubpages = true;      // 是否往下爬子網頁（測試時可關閉，避免連網）

    public SearchService(SearchEngine searchEngine) {
        this(searchEngine, new RankingService());
    }

    public SearchService(SearchEngine searchEngine, RankingService rankingService) {
        this.searchEngine = searchEngine;
        this.rankingService = rankingService;
    }

    /** 開關子網頁爬取 */
    public SearchService setCrawlSubpages(boolean crawl) {
        this.crawlSubpages = crawl;
        return this;
    }

    public String engineName() {
        return searchEngine.name();
    }

    /**
     * 把主題詞（例如「3C」）放在查詢前面；查詢已包含的詞（不分大小寫）不重複加。
     * 例：withTopicTerms("川普", ["3C"]) → "3C 川普"
     */
    public static String withTopicTerms(String query, List<String> terms) {
        // 主題詞放前面，使用者輸入放後面
        StringBuilder sb = new StringBuilder();
        String lower = query.toLowerCase(Locale.ROOT);
        for (String t : terms) {
            if (!lower.contains(t.toLowerCase(Locale.ROOT))) sb.append(t).append(' ');
        }
        return sb.append(query.trim()).toString();
    }

    /** 使用者查詢依空白切成搜尋字詞，例如 "川普 關稅" → [川普, 關稅]（不分大小寫去重） */
    public static List<String> queryTerms(String query) {
        List<String> terms = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String t : query.trim().split("\\s+")) {
            if (!t.isEmpty() && seen.add(t.toLowerCase(Locale.ROOT))) terms.add(t);
        }
        return terms;
    }

    /** 不加主題詞的版本（說明書的簽章） */
    public List<WebPage> search(String query, List<Keyword> keys, int maxResults, int topK)
            throws IOException, InterruptedException {
        return search(query, List.of(), keys, maxResults, topK);
    }

    /**
     * @param query      使用者輸入的搜尋字串
     * @param topicTerms 送給搜尋引擎前要加上的主題詞（search_terms.txt，例如「3C」）
     * @param keys       使用者的關鍵字與權重
     * @param maxResults 向搜尋引擎取得的候選數
     * @param topK       最後回傳前幾名
     * @return 依分數由高到低的網頁清單
     */
    public List<WebPage> search(String query, List<String> topicTerms, List<Keyword> keys, int maxResults, int topK)
            throws IOException, InterruptedException {
        return search(query, topicTerms, keys, maxResults, topK, List.of());
    }

    /**
     * 同上；cappedTopicTerms 為計分時受 1 : 5 上限限制的主題詞（三種語言的 search_terms*.txt，例如「手機」），
     * 不論這次搜尋有沒有加主題詞都會限制。
     */
    public List<WebPage> search(String query, List<String> topicTerms, List<Keyword> keys, int maxResults, int topK,
                                List<String> cappedTopicTerms)
            throws IOException, InterruptedException {
        // 0. 使用者的搜尋字詞也當作關鍵字計分
        List<String> terms = queryTerms(query);
        List<Keyword> allKeys = new ArrayList<>(keys);
        Set<String> existing = new HashSet<>();
        for (Keyword k : keys) existing.add(k.getName().toLowerCase(Locale.ROOT));
        for (String t : terms) {
            if (!existing.contains(t.toLowerCase(Locale.ROOT))) allKeys.add(new Keyword(t, QUERY_TERM_WEIGHT));
        }

        // 1. 取得候選網頁
        List<WebPage> pages = searchEngine.search(withTopicTerms(query, topicTerms), maxResults);
        for (int i = 0; i < pages.size(); i++) {
            pages.get(i).setSearchRank(i + 1);
        }

        // 挑選子網頁連結用的提示詞：搜尋字詞 + 正權重關鍵字
        List<String> hints = new ArrayList<>(terms);
        for (Keyword k : keys) if (k.getWeight() > 0) hints.add(k.getName());

        // 2. 逐一計分（下載網頁是網路 I/O，用 virtual thread 同時進行，總時間約等於最慢的一頁）
        //    根網頁抓得到時，再往下爬子網頁（每頁最多 5 個、最深 2 層），
        //    總分 = 本頁 + 子網頁 × 1/100 + 孫網頁 × 1/1000（SiteCrawler.LEVEL_WEIGHTS）
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (WebPage page : pages) {
                pool.submit(() -> {
                    page.calculateScore(allKeys, terms, cappedTopicTerms);
                    if (crawlSubpages && page.isFetched()) {
                        WebNode root = SiteCrawler.crawl(page, hints);
                        new WebTree(root).calculateScores(allKeys, terms, cappedTopicTerms, SiteCrawler.LEVEL_WEIGHTS);
                        page.setTree(root);
                    }
                    page.markQueryMatch(terms);
                });
            }
        } // close() 會等待全部完成

        // 3. Top-K 排名
        return rankingService.rank(pages, topK);
    }
}
