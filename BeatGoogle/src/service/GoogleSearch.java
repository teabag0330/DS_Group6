package service;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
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

/**
 * 透過 Google Custom Search JSON API 取得候選網頁。
 * 單次請求最多 10 筆，超過時以 start 參數分頁。
 */
public class GoogleSearch implements SearchEngine {

    private static final String ENDPOINT = "https://www.googleapis.com/customsearch/v1";
    private static final int PAGE_SIZE = 10;

    private final String apiKey;
    private final String cx;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public GoogleSearch(String apiKey, String cx) {
        this.apiKey = apiKey;
        this.cx = cx;
    }

    @Override
    public String name() {
        return "Google";
    }

    @Override
    public List<WebPage> search(String query, int limit) throws IOException, InterruptedException {
        List<WebPage> pages = new ArrayList<>();
        for (int start = 1; pages.size() < limit; start += PAGE_SIZE) {
            int num = Math.min(PAGE_SIZE, limit - pages.size());
            List<WebPage> batch = fetch(query, start, num);
            pages.addAll(batch);
            if (batch.size() < num) break; // 沒有更多結果
        }
        return pages;
    }

    private List<WebPage> fetch(String query, int start, int num) throws IOException, InterruptedException {
        String url = ENDPOINT
                + "?key=" + enc(apiKey)
                + "&cx=" + enc(cx)
                + "&q=" + enc(query)
                + "&num=" + num
                + "&start=" + start;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IOException("Google API 回應 HTTP " + resp.statusCode());
        }

        List<WebPage> pages = new ArrayList<>();
        if (Json.parse(resp.body()) instanceof Map<?, ?> root
                && root.get("items") instanceof List<?> items) {
            for (Object o : items) {
                if (o instanceof Map<?, ?> item) {
                    String link = str(item.get("link"));
                    String title = str(item.get("title"));
                    if (!link.isEmpty()) {
                        pages.add(new WebPage(link, title.isEmpty() ? link : title, str(item.get("snippet"))));
                    }
                }
            }
        }
        return pages;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString().trim();
    }
}
