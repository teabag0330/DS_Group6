package com.example.search.phase2;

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
 * 【Phase 2】搜尋引擎檢索：呼叫 Tavily Search API（直接啟用 include_raw_content: true）
 * ============================================================================
 * 職責：
 *   1. 送出 query 與 include_raw_content=true 給 Tavily API，一次拿回網址、摘要與完整正文。
 *   2. 過濾重複網址與重複標題，記下搜尋名次（searchRank），交給 Phase 3 爬蟲與計分。
 */
@Service
public class TavilySearchService {
    private static final String TAVILY_URL = "https://api.tavily.com/search";

    /** Tavily 回傳的單筆候選網頁（含 rawContent 供主頁免重抓直接使用） */
    public record Candidate(String title, String url, String snippet, String rawContent, int searchRank) {
        public Candidate(String title, String url, String snippet, int searchRank) {
            this(title, url, snippet, "", searchRank);
        }

        public Candidate(String title, String url, String snippet) {
            this(title, url, snippet, "", 0);
        }
    }

    private final boolean enabled;
    private final String apiKey;
    private final int fetchResults;
    private final RestClient restClient;

    public TavilySearchService(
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

    public boolean isAvailable() {
        return enabled && !apiKey.isBlank();
    }

    /** 【Phase 2 核心方法】呼叫 Tavily（含 include_raw_content=true）並回傳不重複候選清單 */
    @SuppressWarnings("unchecked")
    public List<Candidate> search(String query, int maxResults) {
        if (!isAvailable()) {
            throw new IllegalStateException("尚未設定 tavily.apiKey，請先在 app/src/main/resources/secrets.properties 填入 Tavily API 金鑰。");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", Math.max(maxResults, fetchResults));
        body.put("include_raw_content", true);

        Map<String, Object> respBody = restClient.post()
                .uri(TAVILY_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + apiKey)
                .body(body)
                .retrieve()
                .body(Map.class);

        List<Candidate> results = new ArrayList<>();
        if (respBody == null || !(respBody.get("results") instanceof List<?> items)) {
            return results;
        }

        Set<String> seenUrls = new HashSet<>();
        Set<String> seenTitles = new HashSet<>();

        for (Object itemObj : items) {
            if (results.size() >= maxResults) break;
            if (!(itemObj instanceof Map<?, ?> item)) continue;

            String title = asString(item.get("title")).trim();
            String url = asString(item.get("url")).trim();
            String snippet = asString(item.get("content"));
            String rawContent = asString(item.get("raw_content"));
            if (title.isEmpty() || url.isEmpty()) continue;

            String urlKey = normalizeUrl(url);
            String titleKey = title.toLowerCase(Locale.ROOT);
            if (!seenUrls.add(urlKey) || !seenTitles.add(titleKey)) continue;

            results.add(new Candidate(title, url, snippet, rawContent, results.size() + 1));
        }
        return results;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String normalizeUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int hash = lower.indexOf('#');
        if (hash >= 0) lower = lower.substring(0, hash);
        while (lower.endsWith("/")) lower = lower.substring(0, lower.length() - 1);
        return lower;
    }
}
