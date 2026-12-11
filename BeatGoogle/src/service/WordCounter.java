package service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 05 WordCounter ｜ 文字計數
 * 從 URL 下載原始 HTML，並計算某個字串出現的次數。
 *
 * 計數規則：
 *   - 不分大小寫
 *   - 先去掉 &lt;script&gt;、&lt;style&gt;、註解與 HTML 標籤，只算使用者看得到的文字，
 *     避免 JavaScript / CSS 裡的字串（如 class 名稱）灌水
 *   - 英文關鍵字要求前後不是英文字母，避免 "RAM" 算到 "program"、"mm" 算到 "comment"
 */
public class WordCounter {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(8);
    private static final int MAX_BYTES = 3_000_000; // 單頁最多讀 3 MB
    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0 Safari/537.36 BeatGoogle/1.0";

    private static final Pattern META_CHARSET =
            Pattern.compile("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_VISIBLE = Pattern.compile(
            "<script\\b.*?</script\\s*>|<style\\b.*?</style\\s*>|<noscript\\b.*?</noscript\\s*>|<nav\\b.*?</nav\\s*>|<footer\\b.*?</footer\\s*>|<!--.*?-->",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]*>");

    private final String url;
    private String html;
    private String text; // 小寫、去除標籤後的可見文字（快取）

    public WordCounter(String url) {
        this.url = url;
    }

    /** 已有 HTML 時使用（例如測試或離線資料），不會再連網 */
    public WordCounter(String url, String html) {
        this.url = url;
        this.html = html;
    }

    /** 從 url 抓取 HTML 並更新 html；已載入過則直接返回 */
    public void load() throws IOException, InterruptedException {
        if (html != null) return;
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(READ_TIMEOUT)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
                    .header("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
                    .GET()
                    .build();
        } catch (IllegalArgumentException e) {
            throw new IOException("網址格式錯誤：" + url);
        }

        HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = resp.body()) {
            int status = resp.statusCode();
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status);
            }
            String contentType = resp.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (!contentType.isEmpty() && !contentType.contains("html") && !contentType.startsWith("text/")) {
                throw new IOException("不是 HTML 內容（" + contentType + "）");
            }
            byte[] bytes = in.readNBytes(MAX_BYTES);
            html = new String(bytes, detectCharset(contentType, bytes));
            text = null;
        }
    }

    public boolean isLoaded() {
        return html != null;
    }

    /** keyword 在網頁中出現的次數；尚未載入時回傳 0 */
    public int count(String keyword) {
        if (html == null) return 0;
        if (text == null) text = toPlainText(html);
        return countIn(text, keyword);
    }

    public String getHtml() {
        return html;
    }

    public String getUrl() {
        return url;
    }

    // ---------------- 靜態工具 ----------------

    /** HTML → 小寫可見文字 */
    public static String toPlainText(String html) {
        String s = NON_VISIBLE.matcher(html).replaceAll(" ");
        s = TAG.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        return s.toLowerCase(Locale.ROOT);
    }

    /** 在已轉小寫的 text 中計算 keyword 出現次數（不重疊；英文需完整單字） */
    public static int countIn(String lowerText, String keyword) {
        if (lowerText == null || keyword == null) return 0;
        String k = keyword.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return 0;
        boolean checkLeft = isAsciiLetter(k.charAt(0));
        boolean checkRight = isAsciiLetter(k.charAt(k.length() - 1));

        int n = 0;
        int from = 0;
        int i;
        while ((i = lowerText.indexOf(k, from)) >= 0) {
            int end = i + k.length();
            boolean leftOk = !checkLeft || i == 0 || !isAsciiLetter(lowerText.charAt(i - 1));
            boolean rightOk = !checkRight || end == lowerText.length() || !isAsciiLetter(lowerText.charAt(end));
            if (leftOk && rightOk) {
                n++;
                from = end;
            } else {
                from = i + 1;
            }
        }
        return n;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** 編碼：先看 Content-Type，再看 HTML 開頭的 meta charset，預設 UTF-8（處理 Big5 等台灣網站） */
    private static Charset detectCharset(String contentType, byte[] bytes) {
        Matcher m = META_CHARSET.matcher(contentType);
        String name = m.find() ? m.group(1) : null;
        if (name == null) {
            String head = new String(bytes, 0, Math.min(bytes.length, 4096), StandardCharsets.ISO_8859_1);
            Matcher hm = META_CHARSET.matcher(head);
            if (hm.find()) name = hm.group(1);
        }
        if (name != null) {
            try {
                return Charset.forName(name);
            } catch (IllegalArgumentException ignored) {
                // 不認得的編碼 → 用 UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }
}
