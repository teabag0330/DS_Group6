package com.example.search.provider;

import com.example.search.model.SearchCandidate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tavily Search API provider preserving original searchRank and published_date.
 */
@Component
@Order(1)
public class TavilySearchProvider implements SearchProvider {
    private static final String TAVILY_URL = "https://api.tavily.com/search";

    private final boolean enabled;
    private final String apiKey;
    private final int fetchResults;
    private final RestClient restClient;

    public TavilySearchProvider(
            @Value("${tavily.enabled:false}") boolean enabled,
            @Value("${tavily.apiKey:}") String apiKey,
            @Value("${tavily.fetchResults:15}") int fetchResults
    ) {
        this.enabled = enabled;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.fetchResults = Math.max(1, fetchResults);
        this.restClient = RestClient.create();
    }

    @Override
    public String providerName() {
        return "tavily";
    }

    @Override
    public boolean isAvailable() {
        return enabled && !apiKey.isBlank();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<SearchCandidate> search(String query, int maxResults) {
        List<SearchCandidate> results = new ArrayList<>();
        if (!isAvailable()) {
            return results;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", Math.max(maxResults, fetchResults));

        Map<String, Object> respBody = restClient.post()
                .uri(TAVILY_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + apiKey)
                .body(body)
                .retrieve()
                .body(Map.class);

        if (respBody == null) {
            return results;
        }

        Set<String> seenUrls = new HashSet<>();
        Set<String> seenTitles = new HashSet<>();

        Object itemsObj = respBody.get("results");
        if (itemsObj instanceof List<?> items) {
            for (Object itemObj : items) {
                if (results.size() >= maxResults) {
                    break;
                }
                if (itemObj instanceof Map<?, ?> item) {
                    String title = asString(item.get("title")).trim();
                    String url = asString(item.get("url")).trim();
                    String content = asString(item.get("content"));
                    String publishedDate = asString(item.get("published_date")).trim();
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
                    results.add(new SearchCandidate(
                            title,
                            url,
                            content,
                            results.size() + 1,
                            publishedDate.isEmpty() ? null : publishedDate
                    ));
                }
            }
        }
        return results;
    }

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
