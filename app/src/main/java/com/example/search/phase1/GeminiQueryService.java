package com.example.search.phase1;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.QueryLanguage;
import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.QueryPreprocessResult;
import com.example.search.model.QueryPreprocessResult.TermClassification;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ============================================================================
 * 【Phase 1】查詢前處理：語言偵測 + AI 切詞與 3C 判斷 + LCS 檢查 + 逾時保底
 * ============================================================================
 * 流程步驟：
 *   1. 先用 QueryLanguage 判斷使用者輸入是繁中、簡中還是英文。
 *   2. 優先呼叫 OpenAI (gpt-4o-mini) 切詞並判斷是否屬於 3C；如果 OpenAI 未設定或失敗，自動改由 Gemini Flash-Lite 接手。
 *   3. 用字元級 LCS（最長共同子序列）檢查 AI 切出來的字有沒有亂改原句，相似度不足 2/3 就重試（最多 2 次）。
 *   4. 若全部超過計時器上限（7500ms）或沒設定金鑰，就直接用「空白切詞」保底，不影響後續搜尋。
 */
@Service
public class GeminiQueryService {
    private static final String GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String OPENAI_API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String DEFAULT_MODEL = "gemini-flash-lite-latest";
    private static final String DEFAULT_OPENAI_MODEL = "gpt-4o-mini";

    @FunctionalInterface
    public interface GeminiClient {
        String generateJson(String prompt);
    }

    private final SearchProperties properties;
    private final KeywordCatalog keywordCatalog;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final String apiKey;
    private final String model;
    private final GeminiClient geminiClient;
    private final String openAiModel;
    private final GeminiClient openAiClient;
    private final ExecutorService aiExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public GeminiQueryService(
            SearchProperties properties,
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            @Value("${gemini.enabled:true}") boolean enabled,
            @Value("${gemini.apiKey:}") String apiKey,
            @Value("${gemini.model:" + DEFAULT_MODEL + "}") String model,
            @Value("${openai.enabled:true}") boolean openaiEnabled,
            @Value("${openai.apiKey:}") String openaiApiKey,
            @Value("${openai.model:" + DEFAULT_OPENAI_MODEL + "}") String openaiModel
    ) {
        this(
                properties,
                keywordCatalog,
                objectMapper,
                enabled,
                apiKey,
                normalizeModelName(model),
                (enabled && apiKey != null && !apiKey.isBlank())
                        ? createRestGeminiClient(normalizeModelName(model), apiKey, properties.aiTimeoutMs(), objectMapper)
                        : null,
                (openaiModel == null || openaiModel.isBlank()) ? DEFAULT_OPENAI_MODEL : openaiModel.trim(),
                (openaiEnabled && openaiApiKey != null && !openaiApiKey.isBlank())
                        ? createRestOpenAiClient(
                                (openaiModel == null || openaiModel.isBlank()) ? DEFAULT_OPENAI_MODEL : openaiModel.trim(),
                                openaiApiKey,
                                properties.aiTimeoutMs())
                        : null
        );
    }

    /** 給單元測試用的建構子：可以塞入假的 AI 回應來測 LCS 重試與逾時 */
    public GeminiQueryService(
            SearchProperties properties,
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            boolean enabled,
            String apiKey,
            GeminiClient geminiClient
    ) {
        this(properties, keywordCatalog, objectMapper, enabled, apiKey, DEFAULT_MODEL, geminiClient, null, null);
    }

    private GeminiQueryService(
            SearchProperties properties,
            KeywordCatalog keywordCatalog,
            ObjectMapper objectMapper,
            boolean enabled,
            String apiKey,
            String model,
            GeminiClient geminiClient,
            String openAiModel,
            GeminiClient openAiClient
    ) {
        this.properties = properties;
        this.keywordCatalog = keywordCatalog;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.geminiClient = geminiClient;
        this.openAiModel = openAiModel;
        this.openAiClient = openAiClient;
    }

    // ------------------------------------------------------------------------
    // Phase 1 主入口：接收原始查詢 → 輸出語言、切詞、是否為 3C、撞名焦點詞
    // ------------------------------------------------------------------------
    public QueryPreprocessResult preprocess(String rawQuery) {
        long startNanos = System.nanoTime();
        String cleanQuery = rawQuery == null ? "" : rawQuery.trim();

        // Step 1.1：偵測語言（繁中 / 簡中 / 英文）
        QueryLanguage lang = QueryLanguage.detect(cleanQuery);

        // Step 1.2：如果 Gemini 和 OpenAI 都沒有可用金鑰，直接用空白切詞保底
        boolean geminiReady = enabled && !apiKey.isBlank() && geminiClient != null;
        boolean openAiReady = openAiClient != null;
        if (!geminiReady && !openAiReady) {
            return buildFallbackResult(cleanQuery, lang, 0, elapsedMs(startNanos), "NO_KEY_FALLBACK", 1.0, null);
        }

        // Step 1.3：在背景執行 AI 呼叫並加上總計時器（aiTimeoutMs = 7500ms）
        AtomicInteger retriesUsed = new AtomicInteger(0);
        CompletableFuture<QueryPreprocessResult> future = CompletableFuture.supplyAsync(
                () -> runAiWithLcsRetries(cleanQuery, lang, startNanos, retriesUsed),
                aiExecutor
        );

        try {
            return future.get(properties.aiTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return buildFallbackResult(
                    cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos),
                    "TIMEOUT_FALLBACK", 1.0, "超過計時器上限 " + properties.aiTimeoutMs() + "ms"
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return buildFallbackResult(
                    cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos),
                    "TIMEOUT_FALLBACK", 1.0, "執行緒被中斷"
            );
        } catch (ExecutionException e) {
            return buildFallbackResult(
                    cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos),
                    "ERROR_FALLBACK", 1.0, e.getCause() != null ? e.getCause().getMessage() : e.getMessage()
            );
        }
    }

    // ------------------------------------------------------------------------
    // Step 1.4：呼叫 AI（OpenAI 優先，失敗換 Gemini）+ LCS 相似度驗證與重試
    // ------------------------------------------------------------------------
    private QueryPreprocessResult runAiWithLcsRetries(
            String cleanQuery,
            QueryLanguage lang,
            long startNanos,
            AtomicInteger retriesUsed
    ) {
        int maxAttempts = 1 + properties.aiMaxRetries();
        double lastLcs = 0.0;
        String lastError = null;
        boolean openAiAvailable = (openAiClient != null);
        boolean geminiAvailable = enabled && !apiKey.isBlank() && geminiClient != null;

        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                return buildFallbackResult(
                        cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos),
                        "TIMEOUT_FALLBACK", 1.0, "超過計時器上限"
                );
            }
            if (attempt > 0) {
                retriesUsed.incrementAndGet();
            }

            try {
                String prompt = buildPrompt(cleanQuery, attempt > 0);
                String rawJson;
                String usedModel = model;

                // 先試 OpenAI (gpt-4o-mini)；如果失敗，立刻改叫 Gemini 備援（後續重試不再重踩失敗的 OpenAI）
                if (openAiAvailable) {
                    try {
                        usedModel = "openai:" + openAiModel;
                        rawJson = openAiClient.generateJson(prompt);
                    } catch (Exception openAiEx) {
                        openAiAvailable = false;
                        if (geminiAvailable) {
                            usedModel = model;
                            rawJson = geminiClient.generateJson(prompt);
                        } else {
                            throw openAiEx;
                        }
                    }
                } else if (geminiAvailable) {
                    usedModel = model;
                    rawJson = geminiClient.generateJson(prompt);
                } else {
                    throw new IllegalStateException("沒有可用的 AI 用戶端");
                }

                // 解析 AI 回傳的 JSON
                String jsonText = stripCodeFences(rawJson);
                GeminiPayload payload = objectMapper.readValue(jsonText, GeminiPayload.class);
                List<TermClassification> terms = normalizeTerms(payload);
                if (terms.isEmpty()) {
                    lastError = "AI 回傳空的 terms";
                    continue;
                }

                // 把切出來的字重新接起來，跟使用者原始輸入做 LCS 相似度檢查
                StringBuilder concatBuilder = new StringBuilder();
                for (TermClassification term : terms) {
                    concatBuilder.append(term.text());
                }
                lastLcs = computeLcsSimilarity(cleanQuery, concatBuilder.toString());

                // 相似度達標（>= 2/3）就採用這份切詞結果
                if (lastLcs >= properties.lcsThreshold()) {
                    boolean any3c = false;
                    for (TermClassification term : terms) {
                        if (term.is3c()) {
                            any3c = true;
                            break;
                        }
                    }
                    boolean overall3c = Boolean.TRUE.equals(payload.overallIs3c()) || any3c;
                    String focusTerm = cleanFocusTerm(payload.focusTerm(), terms);
                    return buildFinalResult(
                            cleanQuery, lang, terms, overall3c, focusTerm,
                            lastLcs, retriesUsed.get(), elapsedMs(startNanos), "AI_OK", usedModel, null
                    );
                }
                lastError = String.format(Locale.ROOT, "LCS %.3f < %.3f", lastLcs, properties.lcsThreshold());
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }

        // 重試後還是失敗 → 保底使用空白切詞
        String fallbackStatus = (lastLcs == 0.0 && lastError != null && !lastError.startsWith("LCS "))
                ? "ERROR_FALLBACK"
                : "LCS_RETRY_FALLBACK";
        return buildFallbackResult(cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos), fallbackStatus, lastLcs, lastError);
    }

    // ------------------------------------------------------------------------
    // 核心演算法：字元級 LCS 相似度（LCS(a, b) / max(|a|, |b|)）
    // ------------------------------------------------------------------------
    public static double computeLcsSimilarity(String raw, String candidate) {
        String a = normalizeForLcs(raw);
        String b = normalizeForLcs(candidate);
        if (a.isEmpty() && b.isEmpty()) return 1.0;
        if (a.isEmpty() || b.isEmpty()) return 0.0;

        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                if (ca == b.charAt(j - 1)) {
                    curr[j] = prev[j - 1] + 1;
                } else {
                    curr[j] = Math.max(prev[j], curr[j - 1]);
                }
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return (double) prev[m] / Math.max(n, m);
    }

    // ------------------------------------------------------------------------
    // 以下為簡單的輔助函式（組 Prompt、組結果、發 HTTP 請求）
    // ------------------------------------------------------------------------
    private String buildPrompt(String query, boolean isRetry) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are a strict 3C (smartphones, laptops, tablets, headphones, cameras, smartwatches, chips, consumer electronics) query analyzer.\n")
                .append("Task:\n")
                .append("1. Segment the user query into constituent search words/morphemes (e.g., split compound phrases like 馬里亞納海溝 -> [\"馬里亞納\", \"海溝\"], 台北牛肉麵推薦 -> [\"台北\", \"牛肉麵\", \"推薦\"], 三角初華 -> [\"三角\", \"初華\"]).\n")
                .append("2. Keep the exact original characters from the query (do NOT translate or replace with synonyms).\n")
                .append("3. For each term, judge whether it is directly a 3C/tech term (is_3c: true/false). Strictly treat person names, places, schools, anime characters, historical paintings, food, news, and nature (e.g., 馬里亞納海溝, 川普, 政治大學, 清明上河圖, 三角初華) as non-3C (overall_is_3c: false).\n")
                .append("4. Set overall_is_3c to true ONLY if the overall query intent is 3C/electronics products, specs, or release dates.\n")
                .append("5. If overall_is_3c is false, check whether any single segmented term could also refer to a 3C brand/chip/product (for example, 馬里亞納 in 馬里亞納海溝 also refers to OPPO MariSilicon 晶片, or 蘋果 in 蘋果派 refers to Apple). Put that single term in focus_term; otherwise set focus_term to null.\n")
                .append("Examples:\n")
                .append("- Query: \"馬里亞納海溝\" -> {\"terms\":[{\"text\":\"馬里亞納\",\"is_3c\":false},{\"text\":\"海溝\",\"is_3c\":false}],\"overall_is_3c\":false,\"focus_term\":\"馬里亞納\"}\n")
                .append("- Query: \"政治大學\" -> {\"terms\":[{\"text\":\"政治\",\"is_3c\":false},{\"text\":\"大學\",\"is_3c\":false}],\"overall_is_3c\":false,\"focus_term\":null}\n")
                .append("- Query: \"iPhone 16 Pro 心得\" -> {\"terms\":[{\"text\":\"iPhone 16 Pro\",\"is_3c\":true},{\"text\":\"心得\",\"is_3c\":false}],\"overall_is_3c\":true,\"focus_term\":null}\n")
                .append("Return ONLY valid JSON.\n");
        if (isRetry) {
            sb.append("IMPORTANT: Your previous output altered the user's characters. Strictly segment using exact substrings from the user query!\n");
        }
        sb.append("User query: ").append(query);
        return sb.toString();
    }

    private QueryPreprocessResult buildFallbackResult(
            String cleanQuery,
            QueryLanguage lang,
            int retries,
            long elapsedMs,
            String status,
            double lcsScore,
            String errorDetail
    ) {
        List<String> rawTokens = splitWhitespaceDedup(cleanQuery);
        List<KeywordDefinition> langKeywords = keywordCatalog.getKeywordsForLanguage(lang);
        String lowerQuery = cleanQuery.toLowerCase(Locale.ROOT);

        List<TermClassification> terms = new ArrayList<>();
        boolean any3c = false;
        for (String token : rawTokens) {
            boolean term3c = matchesKnownPositive3c(token.toLowerCase(Locale.ROOT), langKeywords);
            if (term3c) any3c = true;
            terms.add(new TermClassification(token, term3c));
        }
        if (!any3c && matchesKnownPositive3c(lowerQuery, langKeywords)) {
            any3c = true;
        }
        return buildFinalResult(cleanQuery, lang, terms, any3c, null, lcsScore, retries, elapsedMs, status, model, errorDetail);
    }

    private QueryPreprocessResult buildFinalResult(
            String rawQuery,
            QueryLanguage lang,
            List<TermClassification> terms,
            boolean overallIs3c,
            String focusTerm,
            double lcsScore,
            int retryCount,
            long elapsedMs,
            String status,
            String modelUsed,
            String errorDetail
    ) {
        List<String> wordList = new ArrayList<>();
        for (TermClassification t : terms) {
            wordList.add(t.text());
        }
        String joined = String.join(" ", wordList).trim();
        if (joined.isEmpty()) {
            joined = rawQuery;
        }

        boolean addedTopic = false;
        String topicTerm = null;
        String effectiveQuery = joined;

        // 如果判斷不是 3C，就在前面加上對應語言的主題詞（手機 / 手机 / cellphone）
        if (!overallIs3c && !joined.isEmpty()) {
            String primaryTopic = keywordCatalog.getPrimaryTopicTerm(lang);
            if (!joined.toLowerCase(Locale.ROOT).contains(primaryTopic.toLowerCase(Locale.ROOT))) {
                effectiveQuery = primaryTopic + " " + (focusTerm != null ? focusTerm : joined);
                addedTopic = true;
                topicTerm = primaryTopic;
            }
        }

        return new QueryPreprocessResult(
                rawQuery,
                effectiveQuery,
                lang,
                List.copyOf(terms),
                overallIs3c,
                focusTerm,
                addedTopic,
                topicTerm,
                lcsScore,
                retryCount,
                elapsedMs,
                status,
                modelUsed != null ? modelUsed : model,
                errorDetail
        );
    }

    private static GeminiClient createRestGeminiClient(
            String resolvedModel,
            String apiKey,
            long timeoutMs,
            ObjectMapper objectMapper
    ) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        int readTimeout = (int) Math.min(3500L, Math.max(1500L, timeoutMs));
        rf.setConnectTimeout(Math.min(2000, readTimeout));
        rf.setReadTimeout(readTimeout);
        RestClient client = RestClient.builder().requestFactory(rf).build();
        String url = GEMINI_API_BASE + resolvedModel + ":generateContent";
        String cleanKey = apiKey == null ? "" : apiKey.trim();

        return prompt -> {
            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
                    "generationConfig", Map.of(
                            "temperature", 0.1,
                            "responseMimeType", "application/json"
                    )
            );
            @SuppressWarnings("unchecked")
            Map<String, Object> resp = client.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("x-goog-api-key", cleanKey)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            return extractTextFromGeminiResponse(resp, objectMapper);
        };
    }

    private static GeminiClient createRestOpenAiClient(
            String resolvedModel,
            String apiKey,
            long timeoutMs
    ) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        int readTimeout = (int) Math.min(3500L, Math.max(1500L, timeoutMs));
        rf.setConnectTimeout(Math.min(2000, readTimeout));
        rf.setReadTimeout(readTimeout);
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
            return extractTextFromOpenAiResponse(resp);
        };
    }

    private static String normalizeModelName(String model) {
        if (model == null || model.isBlank()) return DEFAULT_MODEL;
        String m = model.trim();
        if (m.startsWith("models/")) m = m.substring("models/".length());
        return m.isBlank() ? DEFAULT_MODEL : m;
    }

    private static String extractTextFromOpenAiResponse(Map<String, Object> resp) {
        if (resp == null) return "";
        if (!(resp.get("choices") instanceof List<?> choices) || choices.isEmpty()) return "";
        if (!(choices.get(0) instanceof Map<?, ?> choice)) return "";
        if (!(choice.get("message") instanceof Map<?, ?> msg) || msg.get("content") == null) return "";
        return msg.get("content").toString();
    }

    private static String extractTextFromGeminiResponse(Map<String, Object> resp, ObjectMapper mapper) {
        if (resp == null) return "";
        if (!(resp.get("candidates") instanceof List<?> candidates) || candidates.isEmpty()) return "";
        if (!(candidates.get(0) instanceof Map<?, ?> first)) return "";
        if (!(first.get("content") instanceof Map<?, ?> content)) return "";
        if (!(content.get("parts") instanceof List<?> parts) || parts.isEmpty()) return "";
        Object part0 = parts.get(0);
        if (part0 instanceof Map<?, ?> partMap && partMap.get("text") != null) {
            return partMap.get("text").toString();
        }
        try {
            return mapper.writeValueAsString(part0);
        } catch (Exception e) {
            return "";
        }
    }

    private static String cleanFocusTerm(String rawFocus, List<TermClassification> terms) {
        if (rawFocus == null || rawFocus.isBlank()) return null;
        String trimmed = rawFocus.trim();
        for (TermClassification t : terms) {
            if (t.text().equalsIgnoreCase(trimmed)) {
                return t.text();
            }
        }
        return null;
    }

    private static String normalizeForLcs(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static List<String> splitWhitespaceDedup(String query) {
        List<String> tokens = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String t : query.trim().split("\\s+")) {
            if (!t.isBlank() && seen.add(t.toLowerCase(Locale.ROOT))) {
                tokens.add(t);
            }
        }
        return tokens;
    }

    private static boolean matchesKnownPositive3c(String lowerText, List<KeywordDefinition> keywords) {
        if (lowerText.isBlank()) return false;
        for (KeywordDefinition def : keywords) {
            if (def.weight() <= 0) continue;
            if (lowerText.contains(def.name().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static List<TermClassification> normalizeTerms(GeminiPayload payload) {
        if (payload == null || payload.terms() == null) return List.of();
        List<TermClassification> list = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (GeminiTerm t : payload.terms()) {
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
            int firstNewline = t.indexOf('\n');
            if (firstNewline > 0) t = t.substring(firstNewline + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        return t.trim();
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    @PreDestroy
    public void shutdown() {
        aiExecutor.shutdownNow();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GeminiPayload(
            List<GeminiTerm> terms,
            @JsonProperty("overall_is_3c") Boolean overallIs3c,
            @JsonProperty("focus_term") String focusTerm
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GeminiTerm(
            String text,
            @JsonProperty("is_3c") Boolean is3c
    ) {}
}
