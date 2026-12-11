package com.example.search.phase2;

import com.example.search.model.SearchCandidate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ============================================================================
 * 【Phase 2】搜尋引擎檢索：呼叫 Tavily Search API 取得候選網頁清單
 * ============================================================================
 * 職責非常單純：
 *   1. 把查詢字串送給 Tavily API。
 *   2. 取出每筆結果的標題（title）、網址（url）、摘要（content）。
 *   3. 過濾掉重複的網址與重複的標題，記下原本的搜尋名次（searchRank），交給 Phase 3 爬蟲與計分。
 */
@Service
public class TavilySearchProvider {
    private static final String TAVILY_URL = "https://api.tavily.com/search";

    private final boolean enabled;
    private final String apiKey;
    private final int fetchResults;
    private final RestClient restClient;

    public TavilySearchProvider(
            @Value("${tavily.enabled:true}") boolean enabled,
            @Value("${tavily.apiKey:}") String apiKey,
            @Value("${tavily.fetchResults:15}") int fetchResults
    ) {
        this.enabled = enabled;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.fetchResults = Math.max(1, fetchResults);
        this.restClient = RestClient.create();
    }

    public String providerName() {
        return "tavily";
    }

    /** 檢查是否已設定 Tavily API 金鑰 */
    public boolean isAvailable() {
        return enabled && !apiKey.isBlank();
    }

    /**
     * 【Phase 2 核心方法】向 Tavily 搜尋並回傳不重複的候選網頁清單
     */
    @SuppressWarnings("unchecked")
    public List<SearchCandidate> search(String query, int maxResults) {
        if (!isAvailable()) {
            throw new IllegalStateException("尚未設定 tavily.apiKey，請先在 app/src/main/resources/secrets.properties 填入 Tavily API 金鑰。");
        }

        // Step 2.1：準備要送給 Tavily 的 JSON 請求內容
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", Math.max(maxResults, fetchResults));

        // Step 2.2：送出 HTTP POST 請求給 Tavily
        Map<String, Object> respBody = restClient.post()
                .uri(TAVILY_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + apiKey)
                .body(body)
                .retrieve()
                .body(Map.class);

        List<SearchCandidate> results = new ArrayList<>();
        if (respBody == null || !(respBody.get("results") instanceof List<?> items)) {
            return results;
        }

        // Step 2.3：逐筆取出網址與標題，並去掉重複的網址與標題
        Set<String> seenUrls = new HashSet<>();
        Set<String> seenTitles = new HashSet<>();

        for (Object itemObj : items) {
            if (results.size() >= maxResults) {
                break;
            }
            if (!(itemObj instanceof Map<?, ?> item)) {
                continue;
            }

            String title = asString(item.get("title")).trim();
            String url = asString(item.get("url")).trim();
            String snippet = asString(item.get("content"));
            if (title.isEmpty() || url.isEmpty()) {
                continue;
            }

            String urlKey = normalizeUrl(url);
            String titleKey = title.toLowerCase(Locale.ROOT);
            if (seenUrls.contains(urlKey) || seenTitles.contains(titleKey)) {
                continue;
            }

            seenUrls.add(urlKey);
            seenTitles.add(titleKey);
            results.add(new SearchCandidate(title, url, snippet, results.size() + 1));
        }

        return results;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String normalizeUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int hash = lower.indexOf('#');
        if (hash >= 0) {
            lower = lower.substring(0, hash);
        }
        while (lower.endsWith("/")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        return lower;
    }
}
