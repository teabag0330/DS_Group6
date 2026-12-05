package com.example.search.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import com.example.search.config.SearchProperties;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Jsoup-based page fetcher: strips script/style/tags, extracts clean text,
 * discovers same-domain sub-links for Stage 2 WebTree, and falls back to snippet on block/timeout.
 */
@Service
public class JsoupPageFetcher implements PageFetcher {
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) BeatGoogle3C/1.0";
    private static final Set<String> SKIPPED_EXTENSIONS = Set.of(
            ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico",
            ".pdf", ".zip", ".rar", ".mp4", ".mp3", ".css", ".js"
    );

    private final SearchProperties properties;

    public JsoupPageFetcher(SearchProperties properties) {
        this.properties = properties;
    }

    @Override
    public FetchedPage fetch(String url, String fallbackTitle, String fallbackSnippet, int maxChildLinks) {
        if (url != null && url.startsWith("mock://")) {
            return handleMockUrl(url, fallbackTitle, fallbackSnippet, maxChildLinks);
        }
        try {
            int timeoutMs = Math.max(properties.connectTimeoutMs(), properties.readTimeoutMs());
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .timeout(timeoutMs)
                    .followRedirects(true)
                    .get();

            List<String> childUrls = maxChildLinks > 0
                    ? extractSameDomainLinks(doc, url, maxChildLinks)
                    : List.of();

            doc.select("script, style, noscript").remove();
            String bodyText = doc.body() != null ? doc.body().text() : doc.text();
            String docTitle = doc.title().isBlank() ? fallbackTitle : doc.title();
            String combinedText = (docTitle + " " + bodyText).replaceAll("\\s+", " ").trim();

            if (!combinedText.isBlank()) {
                return new FetchedPage(docTitle, combinedText, childUrls);
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Fall back gracefully to Tavily snippet when target blocks scraping or times out.
        }
        String fallbackText = Jsoup.parse(fallbackTitle + " " + fallbackSnippet).text();
        return new FetchedPage(fallbackTitle, fallbackText, List.of());
    }

    /**
     * Parses HTML text directly without network calls (useful for unit testing).
     */
    public FetchedPage parseHtml(String html, String baseUrl, int maxChildLinks) {
        Document doc = Jsoup.parse(html, baseUrl);
        List<String> childUrls = maxChildLinks > 0
                ? extractSameDomainLinks(doc, baseUrl, maxChildLinks)
                : List.of();
        doc.select("script, style, noscript").remove();
        String title = doc.title();
        String bodyText = doc.body() != null ? doc.body().text() : doc.text();
        String combined = (title + " " + bodyText).replaceAll("\\s+", " ").trim();
        return new FetchedPage(title, combined, childUrls);
    }

    private List<String> extractSameDomainLinks(Document doc, String rootUrl, int maxLinks) {
        String rootHost = extractHost(rootUrl);
        if (rootHost == null) {
            return List.of();
        }
        String normalizedRoot = stripFragment(rootUrl);
        Set<String> unique = new LinkedHashSet<>();
        for (Element link : doc.select("a[href]")) {
            if (unique.size() >= maxLinks) break;
            String absUrl = stripFragment(link.absUrl("href"));
            if (absUrl.isBlank() || absUrl.equalsIgnoreCase(normalizedRoot)) continue;
            if (!absUrl.startsWith("http://") && !absUrl.startsWith("https://")) continue;
            String childHost = extractHost(absUrl);
            if (!rootHost.equalsIgnoreCase(childHost)) continue;
            if (hasSkippedExtension(absUrl)) continue;
            unique.add(absUrl);
        }
        return new ArrayList<>(unique);
    }

    private FetchedPage handleMockUrl(String url, String title, String snippet, int maxChildLinks) {
        if ("mock://review.example.com/laptop-thermal-deep".equals(url)) {
            List<String> children = maxChildLinks > 0
                    ? List.of(
                    "mock://review.example.com/laptop-thermal-deep/stress-test",
                    "mock://review.example.com/laptop-thermal-deep/battery-life"
            ).subList(0, Math.min(maxChildLinks, 2))
                    : List.of();
            return new FetchedPage(title, title + " " + snippet, children);
        }
        if ("mock://review.example.com/laptop-thermal-deep/stress-test".equals(url)) {
            return new FetchedPage(
                    "雙烤溫度測試與降頻分析",
                    "雙烤 壓力測試 燒機 溫度測試 FurMark 均溫板 導熱管 散熱表現 無 降頻",
                    List.of()
            );
        }
        if ("mock://review.example.com/laptop-thermal-deep/battery-life".equals(url)) {
            return new FetchedPage(
                    "續航測試與快充實測",
                    "續航測試 PCMark 續航力 75 Wh 100W PD GaN 快充 優缺點",
                    List.of()
            );
        }
        String plain = Jsoup.parse(title + " " + snippet).text();
        return new FetchedPage(title, plain, List.of());
    }

    private String extractHost(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String stripFragment(String url) {
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    private boolean hasSkippedExtension(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        for (String ext : SKIPPED_EXTENSIONS) {
            if (path.endsWith(ext)) return true;
        }
        return false;
    }
}
