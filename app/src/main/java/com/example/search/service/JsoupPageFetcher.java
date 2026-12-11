package com.example.search.service;

import com.example.search.config.SearchProperties;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Jsoup-based page fetcher: strips script/style/tags, extracts clean text and published dates,
 * discovers same-domain sub-links for multi-layer WebTree, and falls back to snippet on block/timeout.
 */
@Service
public class JsoupPageFetcher implements PageFetcher {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Set<String> SKIPPED_EXTENSIONS = Set.of(
            ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico",
            ".pdf", ".zip", ".rar", ".mp4", ".mp3", ".css", ".js"
    );
    private static final Set<String> BOILERPLATE_PATH_TOKENS = Set.of(
            "/login", "/signin", "/signup", "/register", "/logout",
            "/cart", "/checkout", "/privacy", "/terms", "/cookie",
            "/about", "/contact", "/faq", "/help", "/member", "/account",
            "/search", "/tag/", "/author/", "/ads"
    );
    private static final List<String> META_DATE_SELECTORS = List.of(
            "meta[property=article:published_time]",
            "meta[property=og:published_time]",
            "meta[name=pubdate]",
            "meta[name=publish_date]",
            "meta[name=publishdate]",
            "meta[name=date]",
            "meta[itemprop=datePublished]"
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
        String fetchError = null;
        try {
            int timeoutMs = Math.max(properties.connectTimeoutMs(), properties.readTimeoutMs());
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                    .timeout(timeoutMs)
                    .followRedirects(true)
                    .get();

            String publishedDate = extractPublishedDate(doc);
            List<String> childUrls = maxChildLinks > 0
                    ? extractSameDomainLinks(doc, url, maxChildLinks)
                    : List.of();

            doc.select("script, style, noscript, nav, footer").remove();
            String bodyText = doc.body() != null ? doc.body().text() : doc.text();
            String docTitle = doc.title().isBlank() ? fallbackTitle : doc.title();
            String combinedText = (docTitle + " " + bodyText).replaceAll("\\s+", " ").trim();

            if (!combinedText.isBlank()) {
                return new FetchedPage(docTitle, combinedText, childUrls, true, null, publishedDate);
            }
            fetchError = "空白內容";
        } catch (IOException | IllegalArgumentException e) {
            fetchError = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
        }
        String fallbackText = Jsoup.parse(fallbackTitle + " " + fallbackSnippet).text();
        return new FetchedPage(fallbackTitle, fallbackText, List.of(), false, fetchError, null);
    }

    /**
     * Parses HTML text directly without network calls (useful for unit testing).
     */
    public FetchedPage parseHtml(String html, String baseUrl, int maxChildLinks) {
        Document doc = Jsoup.parse(html, baseUrl);
        String publishedDate = extractPublishedDate(doc);
        List<String> childUrls = maxChildLinks > 0
                ? extractSameDomainLinks(doc, baseUrl, maxChildLinks)
                : List.of();
        doc.select("script, style, noscript, nav, footer").remove();
        String title = doc.title();
        String bodyText = doc.body() != null ? doc.body().text() : doc.text();
        String combined = (title + " " + bodyText).replaceAll("\\s+", " ").trim();
        return new FetchedPage(title, combined, childUrls, true, null, publishedDate);
    }

    private String extractPublishedDate(Document doc) {
        for (String selector : META_DATE_SELECTORS) {
            Element meta = doc.selectFirst(selector);
            if (meta != null) {
                String content = meta.attr("content").trim();
                if (!content.isBlank()) {
                    return content;
                }
            }
        }
        Element timeEl = doc.selectFirst("time[datetime]");
        if (timeEl != null) {
            String dt = timeEl.attr("datetime").trim();
            if (!dt.isBlank()) {
                return dt;
            }
        }
        return null;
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
            if (hasSkippedExtension(absUrl) || isBoilerplateLink(absUrl)) continue;
            unique.add(absUrl);
        }
        return new ArrayList<>(unique);
    }

    private boolean isBoilerplateLink(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        for (String token : BOILERPLATE_PATH_TOKENS) {
            if (lower.contains(token)) return true;
        }
        return false;
    }

    private FetchedPage handleMockUrl(String url, String title, String snippet, int maxChildLinks) {
        if ("mock://review.example.com/laptop-thermal-deep".equals(url)) {
            List<String> children = sliceChildren(List.of(
                    "mock://review.example.com/laptop-thermal-deep/stress-test",
                    "mock://review.example.com/laptop-thermal-deep/battery-life"
            ), maxChildLinks);
            return new FetchedPage(title, title + " " + snippet, children, true, null, "2026-11-15");
        }
        if ("mock://review.example.com/laptop-thermal-deep/stress-test".equals(url)) {
            List<String> children = sliceChildren(List.of(
                    "mock://review.example.com/laptop-thermal-deep/stress-test/fan-curve"
            ), maxChildLinks);
            return new FetchedPage(
                    "雙烤溫度測試與降頻分析",
                    "雙烤 壓力測試 燒機 溫度測試 FurMark 均溫板 導熱管 散熱表現 無 降頻",
                    children, true, null, "2026-11-15"
            );
        }
        if ("mock://review.example.com/laptop-thermal-deep/stress-test/fan-curve".equals(url)) {
            List<String> children = sliceChildren(List.of(
                    "mock://review.example.com/laptop-thermal-deep/stress-test/fan-curve/noise-db"
            ), maxChildLinks);
            return new FetchedPage(
                    "風扇轉速曲線與溫控調校",
                    "溫控 效能釋放 滿血版 風扇噪音 散熱表現 實測",
                    children, true, null, "2026-11-15"
            );
        }
        if ("mock://review.example.com/laptop-thermal-deep/stress-test/fan-curve/noise-db".equals(url)) {
            return new FetchedPage(
                    "實測分貝與表面溫度分佈",
                    "溫度測試 風扇噪音 散熱 實測 優缺點",
                    List.of(), true, null, "2026-11-15"
            );
        }
        if ("mock://review.example.com/laptop-thermal-deep/battery-life".equals(url)) {
            return new FetchedPage(
                    "續航測試與快充實測",
                    "續航測試 PCMark 續航力 75 Wh 100W PD GaN 快充 優缺點",
                    List.of(), true, null, "2026-11-15"
            );
        }
        String plain = Jsoup.parse(title + " " + snippet).text();
        return new FetchedPage(title, plain, List.of(), true, null, null);
    }

    private static List<String> sliceChildren(List<String> candidates, int maxChildLinks) {
        if (maxChildLinks <= 0 || candidates.isEmpty()) {
            return List.of();
        }
        return candidates.subList(0, Math.min(maxChildLinks, candidates.size()));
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
