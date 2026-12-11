package com.example.search.phase3;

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
 * ============================================================================
 * 【Phase 3】網頁抓取與清理器（使用 Jsoup）
 * ============================================================================
 * 做三件簡單的事：
 *   1. 下載目標網頁（限制最多下載 512KB，避免被超大網頁拖慢）。
 *   2. 拿掉 <script>、<style>、<noscript>、<nav>、<footer>，只留乾淨的標題與正文。
 *   3. 找出同網站的子網頁連結（排除圖片、PDF、登入、購物車等無關頁），交給 SiteScoringService 建樹。
 *   ※ 如果網站封鎖（403/429）或逾時，自動退回用搜尋引擎給的「標題 + 摘要」計分。
 */
@Service
public class JsoupPageFetcher implements PageFetcher {
    private static final int MAX_BODY_BYTES = 512 * 1024; // 單頁最多下載 512KB
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    // 不抓的檔案副檔名（圖片、壓縮檔、影音、樣式表）
    private static final Set<String> SKIPPED_EXTENSIONS = Set.of(
            ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico",
            ".pdf", ".zip", ".rar", ".mp4", ".mp3", ".css", ".js"
    );

    // 不抓的功能頁路徑（登入、購物車、隱私政策、站內搜尋）
    private static final Set<String> BOILERPLATE_PATH_TOKENS = Set.of(
            "/login", "/signin", "/signup", "/register", "/logout",
            "/cart", "/checkout", "/privacy", "/terms", "/cookie",
            "/about", "/contact", "/faq", "/help", "/member", "/account",
            "/search", "/tag/", "/author/", "/ads"
    );

    private final SearchProperties properties;

    public JsoupPageFetcher(SearchProperties properties) {
        this.properties = properties;
    }

    @Override
    public FetchedPage fetch(String url, String fallbackTitle, String fallbackSnippet, int maxChildLinks) {
        String fetchError;
        try {
            // Step 3.1：用 Jsoup 連線抓 HTML
            int timeoutMs = Math.max(properties.connectTimeoutMs(), properties.readTimeoutMs());
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                    .timeout(timeoutMs)
                    .maxBodySize(MAX_BODY_BYTES)
                    .followRedirects(true)
                    .get();

            // Step 3.2：先從完整 DOM 裡找出同網站子連結
            List<String> childUrls = maxChildLinks > 0
                    ? extractSameDomainLinks(doc, url, maxChildLinks)
                    : List.of();

            // Step 3.3：刪掉導覽列、頁尾與程式碼區塊，只留使用者看得到的文字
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

        // 抓取失敗 → 改用「標題 + 摘要」當正文，避免整頁變 0 分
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

    /** 從 HTML 挑出最多 maxLinks 個「同網域、不是圖片/功能頁」的連結 */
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
            if (!rootHost.equalsIgnoreCase(extractHost(absUrl))) continue;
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
