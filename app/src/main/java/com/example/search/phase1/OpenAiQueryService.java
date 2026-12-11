package com.example.search.phase1;

import com.example.search.config.KeywordCatalog;
import com.example.search.model.Keyword;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ============================================================================
 * 【Phase 1】AI 查詢前處理（OpenAI gpt-4o-mini + LCS 驗證 + 逾時保底）
 * ============================================================================
 * 流程步驟：
 *   1. 呼叫 OpenAI gpt-4o-mini 進行切詞、判斷是否屬於 3C，並抓出 3C 撞名焦點詞（如「馬里亞納」）。
 *   2. 用字元級 LCS（最長共同子序列）檢查 AI 切出的詞有沒有亂改原句，相似度不足 2/3 就重試（最多 2 次）。
 *   3. 若超過計時器上限（6000ms）、發生錯誤或沒設定金鑰，就直接用「空白切詞」保底。
 */
@Service
public class OpenAiQueryService {
    public static final long AI_TIMEOUT_MS = 6000L;
    public static final int MAX_RETRIES = 2;
    public static final double LCS_THRESHOLD = 2.0 / 3.0;
    private static final String OPENAI_API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String DEFAULT_MODEL = "gpt-4o-mini";

    /** 單一 AI 切詞與 3C 判定結果 */
    public record TermClassification(String text, boolean is3c) {}

    /** Phase 1 整理後的完整結果 */
    public record Result(
            String rawQuery,
            String effectiveQuery,
            List<TermClassification> terms,
            boolean overallIs3c,
            String focusTerm,
            double lcsScore,
            int retryCount,
            long elapsedMs,
            String status,
            String model,
            String errorDetail
    ) {
        public List<String> termStrings() {
            List<String> list = new ArrayList<>();
            if (terms != null) {
                for (TermClassification t : terms) list.add(t.text());
            }
            return list;
        }
    }

    @FunctionalInterface
    public interface AiClient {
        String generateJson(String prompt);
    }

    private final KeywordCatalog keywordCatalog;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final String apiKey;
    private final String model;
    private final AiClient aiClient;
    private final long timeoutMs;

    @Autowired
    public OpenAiQueryService(
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            @Value("${openai.enabled:true}") boolean enabled,
            @Value("${openai.apiKey:}") String apiKey,
            @Value("${openai.model:" + DEFAULT_MODEL + "}") String model
    ) {
        this(
                keywordCatalog,
                objectMapper,
                enabled,
                apiKey,
                (model == null || model.isBlank()) ? DEFAULT_MODEL : model.trim(),
                createRestClient((model == null || model.isBlank()) ? DEFAULT_MODEL : model.trim(), apiKey),
                AI_TIMEOUT_MS
        );
    }

    /** 給單元測試用的建構子：可直接注入假 AiClient 與自訂逾時毫秒數 */
    public OpenAiQueryService(
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            boolean enabled,
            String apiKey,
            AiClient aiClient,
            long timeoutMs
    ) {
        this(keywordCatalog, objectMapper, enabled, apiKey, DEFAULT_MODEL, aiClient, timeoutMs);
    }

    private OpenAiQueryService(
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            boolean enabled,
            String apiKey,
            String model,
            AiClient aiClient,
            long timeoutMs
    ) {
        this.keywordCatalog = keywordCatalog;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.aiClient = aiClient;
        this.timeoutMs = timeoutMs;
    }

    /** 【Phase 1 主入口】分析使用者查詢，回傳切詞與 3C 判斷 */
    public Result preprocess(String rawQuery) {
        long startNanos = System.nanoTime();
        String cleanQuery = (rawQuery == null) ? "" : rawQuery.trim();

        if (!enabled || apiKey.isBlank() || aiClient == null) {
            return buildFallback(cleanQuery, 0, elapsedMs(startNanos), "NO_KEY_FALLBACK", 1.0, null);
        }

        AtomicInteger retriesUsed = new AtomicInteger(0);
        CompletableFuture<Result> future = CompletableFuture.supplyAsync(
                () -> runWithLcsRetries(cleanQuery, startNanos, retriesUsed)
        );

        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return buildFallback(cleanQuery, retriesUsed.get(), elapsedMs(startNanos),
                    "TIMEOUT_FALLBACK", 1.0, "超過計時器上限 " + timeoutMs + "ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return buildFallback(cleanQuery, retriesUsed.get(), elapsedMs(startNanos),
                    "TIMEOUT_FALLBACK", 1.0, "執行緒被中斷");
        } catch (Exception e) {
            String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            return buildFallback(cleanQuery, retriesUsed.get(), elapsedMs(startNanos),
                    "ERROR_FALLBACK", 1.0, msg);
        }
    }

    private Result runWithLcsRetries(String cleanQuery, long startNanos, AtomicInteger retriesUsed) {
        double lastLcs = 0.0;
        String lastError = null;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                return buildFallback(cleanQuery, retriesUsed.get(), elapsedMs(startNanos), "TIMEOUT_FALLBACK", 1.0, "超過計時器上限");
            }
            if (attempt > 0) {
                retriesUsed.incrementAndGet();
            }

            try {
                String jsonText = stripCodeFences(aiClient.generateJson(buildPrompt(cleanQuery, attempt > 0)));
                AiPayload payload = objectMapper.readValue(jsonText, AiPayload.class);
                List<TermClassification> terms = normalizeTerms(payload);
                if (terms.isEmpty()) {
                    lastError = "AI 回傳空的 terms";
                    continue;
                }

                // 檢查切出來的字串與原始輸入的字元級 LCS 相似度
                StringBuilder concat = new StringBuilder();
                for (TermClassification t : terms) concat.append(t.text());
                lastLcs = computeLcsSimilarity(cleanQuery, concat.toString());

                if (lastLcs >= LCS_THRESHOLD) {
                    boolean any3c = terms.stream().anyMatch(TermClassification::is3c);
                    boolean overall3c = Boolean.TRUE.equals(payload.overallIs3c()) || any3c;
                    String focusTerm = cleanFocusTerm(payload.focusTerm(), terms);
                    return buildFinalResult(cleanQuery, terms, overall3c, focusTerm,
                            lastLcs, retriesUsed.get(), elapsedMs(startNanos), "AI_OK", null);
                }
                lastError = String.format(Locale.ROOT, "LCS %.3f < %.3f", lastLcs, LCS_THRESHOLD);
            } catch (Exception e) {
                lastError = (e.getMessage() == null) ? e.getClass().getSimpleName() : e.getMessage();
            }
        }

        String status = (lastLcs == 0.0 && lastError != null && !lastError.startsWith("LCS "))
                ? "ERROR_FALLBACK" : "LCS_RETRY_FALLBACK";
        return buildFallback(cleanQuery, retriesUsed.get(), elapsedMs(startNanos), status, lastLcs, lastError);
    }

    /** 【核心演算法】動態規劃計算字元級 LCS 相似度：LCS(a, b) / max(|a|, |b|) */
    public static double computeLcsSimilarity(String raw, String candidate) {
        String a = raw == null ? "" : raw.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        String b = candidate == null ? "" : candidate.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        if (a.isEmpty() && b.isEmpty()) return 1.0;
        if (a.isEmpty() || b.isEmpty()) return 0.0;

        int n = a.length(), m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                curr[j] = (ca == b.charAt(j - 1)) ? prev[j - 1] + 1 : Math.max(prev[j], curr[j - 1]);
            }
            int[] tmp = prev; prev = curr; curr = tmp;
        }
        return (double) prev[m] / Math.max(n, m);
    }

    private static String buildPrompt(String query, boolean isRetry) {
        String retryHint = isRetry
                ? "IMPORTANT: Your previous output altered the user's characters. Strictly use exact substrings from the user query!\n"
                : "";
        return """
                You are a strict 3C (smartphones, laptops, tablets, headphones, cameras, smartwatches, chips, consumer electronics) query analyzer.
                Task:
                1. Segment the user query into constituent search words (e.g., 馬里亞納海溝 -> ["馬里亞納", "海溝"], 三角初華 -> ["三角", "初華"]).
                2. Keep the exact original characters from the query (do NOT translate or replace with synonyms).
                3. For each term, judge whether it is directly a 3C/tech term (is_3c: true/false). Strictly treat person names, places, schools, anime characters, historical paintings, food, news, and nature (e.g., 馬里亞納海溝, 川普, 政治大學, 清明上河圖, 三角初華) as non-3C (overall_is_3c: false).
                4. Set overall_is_3c to true ONLY if the overall query intent is 3C/electronics products, specs, or release dates.
                5. If overall_is_3c is false, check whether any single term also refers to a 3C brand/chip/product (e.g., 馬里亞納 in 馬里亞納海溝 refers to OPPO MariSilicon 晶片). Put that single term in focus_term; otherwise null.
                Examples:
                - "馬里亞納海溝" -> {"terms":[{"text":"馬里亞納","is_3c":false},{"text":"海溝","is_3c":false}],"overall_is_3c":false,"focus_term":"馬里亞納"}
                - "政治大學" -> {"terms":[{"text":"政治","is_3c":false},{"text":"大學","is_3c":false}],"overall_is_3c":false,"focus_term":null}
                - "iPhone 16 Pro 心得" -> {"terms":[{"text":"iPhone 16 Pro","is_3c":true},{"text":"心得","is_3c":false}],"overall_is_3c":true,"focus_term":null}
                Return ONLY valid JSON.
                """ + retryHint + "User query: " + query;
    }

    private Result buildFallback(String cleanQuery, int retries, long elapsedMs, String status, double lcsScore, String errorDetail) {
        List<String> tokens = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String t : cleanQuery.split("\\s+")) {
            if (!t.isBlank() && seen.add(t.toLowerCase(Locale.ROOT))) tokens.add(t);
        }

        List<Keyword.Definition> allKeywords = keywordCatalog.getAllKeywords();
        List<TermClassification> terms = new ArrayList<>();
        boolean any3c = false;
        for (String token : tokens) {
            boolean term3c = matchesPositiveKeyword(token.toLowerCase(Locale.ROOT), allKeywords);
            if (term3c) any3c = true;
            terms.add(new TermClassification(token, term3c));
        }
        if (!any3c && matchesPositiveKeyword(cleanQuery.toLowerCase(Locale.ROOT), allKeywords)) {
            any3c = true;
        }
        return buildFinalResult(cleanQuery, terms, any3c, null, lcsScore, retries, elapsedMs, status, errorDetail);
    }

    private static Result buildFinalResult(
            String rawQuery,
            List<TermClassification> terms,
            boolean overallIs3c,
            String focusTerm,
            double lcsScore,
            int retryCount,
            long elapsedMs,
            String status,
            String errorDetail
    ) {
        List<String> words = new ArrayList<>();
        for (TermClassification t : terms) words.add(t.text());
        String joined = String.join(" ", words).trim();
        if (joined.isEmpty()) joined = rawQuery;

        String effectiveQuery = joined;
        if (!overallIs3c && !joined.isEmpty() && !joined.contains(KeywordCatalog.PRIMARY_TOPIC_TERM)) {
            effectiveQuery = KeywordCatalog.PRIMARY_TOPIC_TERM + " " + (focusTerm != null ? focusTerm : joined);
        }

        return new Result(rawQuery, effectiveQuery, List.copyOf(terms), overallIs3c, focusTerm,
                lcsScore, retryCount, elapsedMs, status, "openai:" + DEFAULT_MODEL, errorDetail);
    }

    private static AiClient createRestClient(String resolvedModel, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) return null;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(2000);
        rf.setReadTimeout(4500);
        RestClient client = RestClient.builder().requestFactory(rf).build();
        String cleanKey = apiKey.trim();

        return prompt -> {
            Map<String, Object> body = Map.of(
                    "model", resolvedModel,
                    "temperature", 0.1,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(
                            Map.of("role", "system", "content", "Return ONLY valid JSON matching the user's schema."),
                            Map.of("role", "user", "content", prompt)
                    )
            );
            @SuppressWarnings("unchecked")
            Map<String, Object> resp = client.post()
                    .uri(OPENAI_API_URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + cleanKey)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            if (resp == null || !(resp.get("choices") instanceof List<?> choices) || choices.isEmpty()) return "";
            if (!(choices.get(0) instanceof Map<?, ?> choice)) return "";
            if (!(choice.get("message") instanceof Map<?, ?> msg) || msg.get("content") == null) return "";
            return msg.get("content").toString();
        };
    }

    private static boolean matchesPositiveKeyword(String lowerText, List<Keyword.Definition> keywords) {
        if (lowerText.isBlank()) return false;
        for (Keyword.Definition def : keywords) {
            if (def.weight() > 0 && lowerText.contains(def.name().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static String cleanFocusTerm(String rawFocus, List<TermClassification> terms) {
        if (rawFocus == null || rawFocus.isBlank()) return null;
        String trimmed = rawFocus.trim();
        for (TermClassification t : terms) {
            if (t.text().equalsIgnoreCase(trimmed)) return t.text();
        }
        return null;
    }

    private static List<TermClassification> normalizeTerms(AiPayload payload) {
        if (payload == null || payload.terms() == null) return List.of();
        List<TermClassification> list = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (AiTerm t : payload.terms()) {
            if (t == null || t.text() == null || t.text().isBlank()) continue;
            String clean = t.text().trim();
            if (seen.add(clean.toLowerCase(Locale.ROOT))) {
                list.add(new TermClassification(clean, Boolean.TRUE.equals(t.is3c())));
            }
        }
        return list;
    }

    private static String stripCodeFences(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        return t.trim();
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record AiPayload(
            List<AiTerm> terms,
            @JsonProperty("overall_is_3c") Boolean overallIs3c,
            @JsonProperty("focus_term") String focusTerm
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record AiTerm(
            String text,
            @JsonProperty("is_3c") Boolean is3c
    ) {}
}
