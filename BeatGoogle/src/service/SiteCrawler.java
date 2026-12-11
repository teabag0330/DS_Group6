package service;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import model.WebNode;
import model.WebPage;

/**
 * 子網頁爬蟲：從根網頁的連結往下抓，建成 WebTree。
 *   - 每個網頁最多抓 MAX_CHILDREN（5）個子網頁，最深 MAX_DEPTH（2）層
 *   - 只抓同一個網站（同網域，www 不計）的 HTML 網頁，同一棵樹裡不重複
 *   - 連結文字或網址含有搜尋字詞／關鍵字的優先，其餘依網頁中出現的順序
 *   - 同一層的子網頁同時下載（virtual thread）；抓不到的子網頁直接略過
 * 計分時各層權重見 LEVEL_WEIGHTS：本頁 × 1、子網頁 × 1/100、孫網頁 × 1/1000。
 */
public final class SiteCrawler {

    public static final int MAX_CHILDREN = 5;
    public static final int MAX_DEPTH = 2;
    /** 各層權重（以根網頁為準）：[本頁, 子網頁, 孫網頁] */
    public static final double[] LEVEL_WEIGHTS = {1, 1.0 / 100, 1.0 / 1000};
    /** 每一層子網頁最多等幾秒 */
    public static final int LEVEL_TIMEOUT_SECONDS = 10;

    private static final Pattern LINK = Pattern.compile(
            "<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>(.*?)</title\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SKIP_EXT = Pattern.compile(
            ".*\\.(jpe?g|png|gif|webp|svg|ico|bmp|pdf|zip|rar|7z|gz|mp3|mp4|mov|avi|css|js|json|xml|rss|apk|exe|dmg)$");

    private SiteCrawler() {}

    /**
     * 以已載入 HTML 的 rootPage 為根，往下抓子網頁並回傳根節點。
     * hints：用來挑選連結的詞（使用者搜尋字詞 + 正權重關鍵字）。
     */
    public static WebNode crawl(WebPage rootPage, List<String> hints) {
        WebNode root = new WebNode(rootPage);
        if (!rootPage.isFetched()) return root;
        Set<String> visited = new HashSet<>();
        visited.add(key(rootPage.getUrl()));
        String host = host(rootPage.getUrl());

        List<WebNode> level = List.of(root);
        for (int depth = 1; depth <= MAX_DEPTH && !level.isEmpty(); depth++) {
            // 1. 每個節點挑出最多 5 個候選連結
            Map<WebNode, List<String>> candidates = new LinkedHashMap<>();
            for (WebNode node : level) {
                String html = node.getWebPage().getHtml();
                if (html == null) continue;
                candidates.put(node, pickLinks(html, node.getWebPage().getUrl(), host, hints, visited, MAX_CHILDREN));
            }
            // 2. 同一層全部同時下載
            //    每層最多等 LEVEL_TIMEOUT 秒，來不及下載完的子網頁直接略過（避免慢網站拖住整個搜尋）
            Map<String, WebPage> fetched = new java.util.concurrent.ConcurrentHashMap<>();
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            for (List<String> urls : candidates.values()) {
                for (String url : urls) {
                    pool.submit(() -> {
                        WordCounter counter = new WordCounter(url);
                        try {
                            counter.load();
                            fetched.put(url, new WebPage(url, titleOf(counter.getHtml(), url), "", counter));
                        } catch (Exception e) {
                            // 抓不到的子網頁略過
                        }
                    });
                }
            }
            pool.shutdown();
            try {
                if (!pool.awaitTermination(LEVEL_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)) pool.shutdownNow();
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
                break;
            }
            Map<String, WebPage> done = new java.util.HashMap<>(fetched); // 只用時間內完成的
            // 3. 依原本順序接到父節點底下
            List<WebNode> next = new ArrayList<>();
            for (Map.Entry<WebNode, List<String>> e : candidates.entrySet()) {
                for (String url : e.getValue()) {
                    WebPage p = done.get(url);
                    if (p == null) continue;
                    WebNode child = new WebNode(p);
                    e.getKey().addChild(child);
                    next.add(child);
                }
            }
            level = next;
        }
        return root;
    }

    /** 從 html 挑出最多 limit 個同網站、尚未拜訪的連結，並加進 visited */
    static List<String> pickLinks(String html, String baseUrl, String host, List<String> hints,
                                  Set<String> visited, int limit) {
        URI base;
        try {
            base = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            return List.of();
        }
        List<String> urls = new ArrayList<>();
        List<Integer> relevance = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Matcher m = LINK.matcher(html);
        while (m.find()) {
            String href = m.group(1).replace("&amp;", "&").trim();
            String url = resolve(base, href);
            if (url == null || !host.equals(host(url))) continue;
            String k = key(url);
            if (visited.contains(k) || !seen.add(k)) continue;
            String text = WordCounter.toPlainText(m.group(2)) + " " + decode(url).toLowerCase(Locale.ROOT);
            int r = 0;
            for (String h : hints) {
                if (!h.isBlank() && text.contains(h.toLowerCase(Locale.ROOT))) r++;
            }
            urls.add(url);
            relevance.add(r);
        }
        // 相關度高的優先，同分維持網頁中的順序（穩定排序）
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) idx.add(i);
        idx.sort((a, b) -> Integer.compare(relevance.get(b), relevance.get(a)));
        List<String> picked = new ArrayList<>();
        for (int i : idx) {
            if (picked.size() >= limit) break;
            picked.add(urls.get(i));
            visited.add(key(urls.get(i)));
        }
        return picked;
    }

    /** 給測試用 */
    public static List<String> pickLinksForTest(String html, String baseUrl, List<String> hints,
                                                Set<String> visited, int limit) {
        return pickLinks(html, baseUrl, host(baseUrl), hints, visited, limit);
    }

    /** 相對網址 → 絕對網址；只接受 http(s)、去掉 #片段、略過圖片／檔案 */
    private static String resolve(URI base, String href) {
        if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:")
                || href.startsWith("mailto:") || href.startsWith("tel:")) return null;
        try {
            URI u = base.resolve(href.replace(" ", "%20"));
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            String path = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT);
            if (SKIP_EXT.matcher(path).matches()) return null;
            return new URI(u.getScheme(), u.getRawAuthority() == null ? null : u.getAuthority(),
                    u.getPath(), u.getQuery(), null).toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 網域（小寫、去掉 www.）；無法解析時回傳空字串 */
    static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            if (h == null) return "";
            h = h.toLowerCase(Locale.ROOT);
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 判斷重複用的網址：不分 http/https、www、結尾斜線 */
    private static String key(String url) {
        String k = url.toLowerCase(Locale.ROOT).replaceFirst("^https?://(www\\.)?", "");
        return k.endsWith("/") ? k.substring(0, k.length() - 1) : k;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    /** 網頁 <title>；沒有時用網址 */
    static String titleOf(String html, String url) {
        if (html != null) {
            Matcher m = TITLE.matcher(html);
            if (m.find()) {
                String t = m.group(1).replaceAll("\\s+", " ").replace("&amp;", "&").replace("&quot;", "\"")
                        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").trim();
                if (!t.isEmpty()) return t.length() > 120 ? t.substring(0, 120) + "…" : t;
            }
        }
        return url;
    }
}
