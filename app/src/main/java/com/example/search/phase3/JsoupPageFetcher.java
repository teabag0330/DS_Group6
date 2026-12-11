package com.example.search.phase3;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ============================================================================
 * 【Phase 3】網頁抓取與清理器（使用 Jsoup）
 * ============================================================================
 * 職責：
 *   1. 下載子網頁（或當 Tavily 沒附 raw_content 時下載主頁），設定短超時 2000ms 與 512KB 上限。
 *   2. 拿掉 <script>、<style>、<noscript>、<nav>、<footer>，只留乾淨標題與純文字。
 *   3. 抓失敗時（如 403/429/逾時）直接退回「標題 + 摘要」，避免好文章變 0 分。
 */
@Service
public class JsoupPageFetcher {
    public static final int FETCH_TIMEOUT_MS = 2000;
    private static final int MAX_BODY_BYTES = 512 * 1024;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Pattern TEXT_URL_PATTERN = Pattern.compile("https?://[^\\s)\\]\"'<>]+");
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

    /** 單一網頁抓取後的結果 */
    public record FetchedPage(
            String title,
            String plainText,
            List<String> sameDomainChildUrls,
            boolean fetched,
            String fetchError
    ) {
        public FetchedPage(String title, String plainText, List<String> sameDomainChildUrls) {
            this(title, plainText, sameDomainChildUrls, true, null);
        }
    }

    /** 連線下載網頁並清出純文字與同網域子連結；失敗時改用摘要 */
    public FetchedPage fetch(String url, String fallbackTitle, String fallbackSnippet, int maxChildLinks) {
        String fetchError;
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                    .timeout(FETCH_TIMEOUT_MS)
                    .maxBodySize(MAX_BODY_BYTES)
                    .followRedirects(true)
                    .get();

            List<String> childUrls = maxChildLinks > 0
                    ? extractSameDomainLinks(doc, url, maxChildLinks)
                    : List.of();

            doc.select("script, style, noscript, nav, footer").remove();
            String bodyText = doc.body() != null ? doc.body().text() : doc.text();
            String docTitle = doc.title().isBlank() ? fallbackTitle : doc.title();
            String combinedText = (docTitle + " " + bodyText).replaceAll("\\s+", " ").trim();

            if (!combinedText.isBlank()) {
                return new FetchedPage(docTitle, combinedText, childUrls, true, null);
            }
            fetchError = "空白內容";
        } catch (IOException | IllegalArgumentException e) {
            fetchError = (e.getMessage() == null || e.getMessage().isBlank())
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
        }

        // 抓取失敗 → 改用搜尋引擎給的「標題 + 摘要」計分
        String fallbackText = Jsoup.parse(fallbackTitle + " " + fallbackSnippet).text();
        return new FetchedPage(fallbackTitle, fallbackText, List.of(), false, fetchError);
    }

    /** 直接解析 HTML 字串（不連網，供單元測試用） */
    public FetchedPage parseHtml(String html, String baseUrl, int maxChildLinks) {
        Document doc = Jsoup.parse(html, baseUrl);
        List<String> childUrls = maxChildLinks > 0
                ? extractSameDomainLinks(doc, baseUrl, maxChildLinks)
                : List.of();
        doc.select("script, style, noscript, nav, footer").remove();
        String title = doc.title();
        String bodyText = doc.body() != null ? doc.body().text() : doc.text();
        String combined = (title + " " + bodyText).replaceAll("\\s+", " ").trim();
        return new FetchedPage(title, combined, childUrls, true, null);
    }

    /** 從 Tavily raw_content（Markdown / 純文字）裡挑出同網域子連結，不必另外下載主頁 HTML */
    public List<String> extractSameDomainLinksFromText(String rawText, String rootUrl, int maxLinks) {
        String rootHost = extractHost(rootUrl);
        if (rootHost == null || rawText == null || rawText.isBlank() || maxLinks <= 0) {
            return List.of();
        }
        String normalizedRoot = stripFragment(rootUrl);
        Set<String> unique = new LinkedHashSet<>();
        Matcher m = TEXT_URL_PATTERN.matcher(rawText);
        while (m.find() && unique.size() < maxLinks) {
            String candidate = stripFragment(m.group());
            if (isValidChildUrl(candidate, normalizedRoot, rootHost)) {
                unique.add(candidate);
            }
        }
        return new ArrayList<>(unique);
    }

    private List<String> extractSameDomainLinks(Document doc, String rootUrl, int maxLinks) {
        String rootHost = extractHost(rootUrl);
        if (rootHost == null) return List.of();
        String normalizedRoot = stripFragment(rootUrl);
        Set<String> unique = new LinkedHashSet<>();

        for (Element link : doc.select("a[href]")) {
            if (unique.size() >= maxLinks) break;
            String absUrl = stripFragment(link.absUrl("href"));
            if (isValidChildUrl(absUrl, normalizedRoot, rootHost)) {
                unique.add(absUrl);
            }
        }
        return new ArrayList<>(unique);
    }

    private boolean isValidChildUrl(String absUrl, String normalizedRoot, String rootHost) {
        if (absUrl.isBlank() || absUrl.equalsIgnoreCase(normalizedRoot)) return false;
        if (!absUrl.startsWith("http://") && !absUrl.startsWith("https://")) return false;
        if (!rootHost.equalsIgnoreCase(extractHost(absUrl))) return false;
        return !hasSkippedExtension(absUrl) && !isBoilerplateLink(absUrl);
    }

    private boolean isBoilerplateLink(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        for (String token : BOILERPLATE_PATH_TOKENS) {
            if (lower.contains(token)) return true;
        }
        return false;
    }

    private static String extractHost(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String stripFragment(String url) {
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    private static boolean hasSkippedExtension(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        for (String ext : SKIPPED_EXTENSIONS) {
            if (path.endsWith(ext)) return true;
        }
        return false;
    }
}
