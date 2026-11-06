package com.example.search.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class TavilySearchService {

    private static final String TAVILY_URL = "https://api.tavily.com/search";
    private static final int MAX_RESULTS = 10;
    // 多抓一些，去除重複後仍能湊滿 MAX_RESULTS 筆
    private static final int FETCH_RESULTS = 15;

    @Value("${tavily.enabled:false}")
    private boolean enabled;

    @Value("${tavily.apiKey:}")
    private String apiKey;

    private final RestTemplate restTemplate = new RestTemplate();

    /** 單筆搜尋結果：標題、網址、摘要 */
    public record SearchResult(String title, String url, String content) {}

    public boolean isConfigured() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    @SuppressWarnings("unchecked")
    public List<SearchResult> search(String query) {
        List<SearchResult> results = new ArrayList<>();

        if (!isConfigured()) {
            return results;
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey.trim());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", FETCH_RESULTS);

        HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

        ResponseEntity<Map<String, Object>> resp = restTemplate.postForEntity(
                TAVILY_URL, request, (Class<Map<String, Object>>) (Class<?>) Map.class);
        Map<String, Object> respBody = resp.getBody();
        if (respBody == null) {
            return results;
        }

        // Tavily 可能回傳「網址不同但其實是同一頁」的結果
        // （例如 Wikipedia 的 /wiki/Iphone 與 /wiki/IPhone），這裡用網址與標題去重
        Set<String> seenUrls = new HashSet<>();
        Set<String> seenTitles = new HashSet<>();

        Object itemsObj = respBody.get("results");
        if (itemsObj instanceof List<?> items) {
            for (Object itemObj : items) {
                if (results.size() >= MAX_RESULTS) {
                    break;
                }
                if (itemObj instanceof Map<?, ?> item) {
                    String title = asString(item.get("title")).trim();
                    String url = asString(item.get("url")).trim();
                    String content = asString(item.get("content"));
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
                    results.add(new SearchResult(title, url, content));
                }
            }
        }

        return results;
    }

    /** 去掉 http/https、www.、結尾斜線並轉小寫，讓同一頁的不同寫法視為相同 */
    private static String normalizeUrl(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        u = u.replaceFirst("^https?://", "");
        u = u.replaceFirst("^www\\.", "");
        u = u.replaceFirst("#.*$", "");
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private static String asString(Object o) {
        return o == null ? "" : o.toString();
    }
}
