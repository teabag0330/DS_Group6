package service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import model.WebPage;
import util.Json;

/** 透過 Tavily Search API 取得候選網頁（沒有 Google 金鑰時的替代來源）。 */
public class TavilySearch implements SearchEngine {

    private static final String ENDPOINT = "https://api.tavily.com/search";

    private final String apiKey;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public TavilySearch(String apiKey) {
        this.apiKey = apiKey;
    }

    @Override
    public String name() {
        return "Tavily";
    }

    @Override
    public List<WebPage> search(String query, int limit) throws IOException, InterruptedException {
        String body = "{\"query\":" + Json.quote(query) + ",\"max_results\":" + limit + "}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(ENDPOINT))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IOException("Tavily API 回應 HTTP " + resp.statusCode());
        }

        List<WebPage> pages = new ArrayList<>();
        if (Json.parse(resp.body()) instanceof Map<?, ?> root
                && root.get("results") instanceof List<?> results) {
            for (Object o : results) {
                if (pages.size() >= limit) break;
                if (o instanceof Map<?, ?> item) {
                    String url = str(item.get("url"));
                    String title = str(item.get("title"));
                    if (!url.isEmpty()) {
                        pages.add(new WebPage(url, title.isEmpty() ? url : title, str(item.get("content"))));
                    }
                }
            }
        }
        return pages;
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString().trim();
    }
}
