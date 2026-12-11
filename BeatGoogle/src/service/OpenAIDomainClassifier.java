package service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import util.Json;

/**
 * 用 OpenAI 模型判斷使用者的搜尋字詞是否屬於 3C 領域。
 *   - 屬於 3C → 不加主題詞（例如「手機」），直接用使用者輸入搜尋
 *   - 不屬於 3C → 照常在前面加上主題詞
 * 角色與判斷規則放在 domain_prompt.txt，修改後不用重啟伺服器。
 * 呼叫失敗時回傳 null，由呼叫端照原本的做法（加上主題詞）處理。
 */
public class OpenAIDomainClassifier {

    private static final String ENDPOINT = "https://api.openai.com/v1/chat/completions";
    private static final Path PROMPT_FILE = Path.of("domain_prompt.txt");
    private static final int CACHE_LIMIT = 500;

    /** 判斷結果：is3c 是否屬於 3C；reason 模型給的簡短理由 */
    public record Result(boolean is3c, String reason) {}

    private final String apiKey;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, Result> cache = new ConcurrentHashMap<>(); // 同一個查詢不重複呼叫模型

    public OpenAIDomainClassifier(String apiKey, String model) {
        this.apiKey = apiKey;
        this.model = model;
    }

    public String model() { return model; }

    /** 回傳判斷結果；模型呼叫失敗或回覆無法解析時回傳 null */
    public Result classify(String query) {
        String key = query.trim().toLowerCase(java.util.Locale.ROOT);
        Result cached = cache.get(key);
        if (cached != null) return cached;
        try {
            String body = "{\"model\":" + Json.quote(model)
                    + ",\"response_format\":{\"type\":\"json_object\"}"
                    + ",\"messages\":["
                    + "{\"role\":\"system\",\"content\":" + Json.quote(prompt()) + "},"
                    + "{\"role\":\"user\",\"content\":" + Json.quote("搜尋字詞：" + query.trim()) + "}]}";
            HttpRequest req = HttpRequest.newBuilder(URI.create(ENDPOINT))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                System.err.println("[3C 判斷] OpenAI 回應 HTTP " + resp.statusCode());
                return null;
            }
            Result r = parseReply(resp.body());
            if (r != null) {
                if (cache.size() >= CACHE_LIMIT) cache.clear();
                cache.put(key, r);
            }
            return r;
        } catch (IOException | RuntimeException e) {
            System.err.println("[3C 判斷] 失敗：" + e.getMessage());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** 解析 Chat Completions 回應：choices[0].message.content 裡的 {"is_3c":…, "reason":…} */
    static Result parseReply(String responseBody) {
        if (!(Json.parse(responseBody) instanceof Map<?, ?> root)) return null;
        if (!(root.get("choices") instanceof List<?> choices) || choices.isEmpty()) return null;
        if (!(choices.get(0) instanceof Map<?, ?> choice)) return null;
        if (!(choice.get("message") instanceof Map<?, ?> msg) || msg.get("content") == null) return null;
        Object content;
        try {
            content = Json.parse(msg.get("content").toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!(content instanceof Map<?, ?> m) || !(m.get("is_3c") instanceof Boolean is3c)) return null;
        Object reason = m.get("reason");
        return new Result(is3c, reason == null ? "" : reason.toString().trim());
    }

    /** 給測試用 */
    public static Result parseReplyForTest(String responseBody) {
        return parseReply(responseBody);
    }

    private static String prompt() throws IOException {
        if (Files.exists(PROMPT_FILE)) return Files.readString(PROMPT_FILE, StandardCharsets.UTF_8);
        return "判斷使用者的搜尋字詞是否屬於 3C（電腦、通訊、消費性電子產品）領域。"
                + "只回傳 JSON：{\"is_3c\": true 或 false, \"reason\": \"一句話說明\"}";
    }
}
