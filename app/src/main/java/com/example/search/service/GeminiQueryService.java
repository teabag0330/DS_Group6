package com.example.search.service;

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
 * Phase 1 query preprocessor using Google AI Studio (Gemini Flash-Lite) with OpenAI (gpt-4o-mini) fallback:
 * detects query language, segments terms and checks strict 3C domain relevance,
 * validates consistency with LCS (>= threshold), enforces retries and total timeout,
 * and falls back gracefully to raw whitespace tokenization.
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

    /** Constructor for deterministic unit testing with a mock GeminiClient. */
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

    private static String normalizeModelName(String model) {
        if (model == null || model.isBlank()) {
            return DEFAULT_MODEL;
        }
        String m = model.trim();
        if (m.startsWith("models/")) {
            m = m.substring("models/".length());
        }
        return m.isBlank() ? DEFAULT_MODEL : m;
    }

    private static GeminiClient createRestGeminiClient(
            String resolvedModel,
            String apiKey,
            long timeoutMs,
            ObjectMapper objectMapper
    ) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        int timeout = (int) Math.min(2500L, Math.max(1000L, timeoutMs));
        rf.setConnectTimeout(timeout);
        rf.setReadTimeout(timeout);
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
        int timeout = (int) Math.min(3500L, Math.max(1000L, timeoutMs));
        rf.setConnectTimeout(timeout);
        rf.setReadTimeout(timeout);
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

    private static String extractTextFromOpenAiResponse(Map<String, Object> resp) {
        if (resp == null) return "";
        Object choicesObj = resp.get("choices");
        if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()) return "";
        Object firstObj = choices.get(0);
        if (!(firstObj instanceof Map<?, ?> choice)) return "";
        Object msgObj = choice.get("message");
        if (!(msgObj instanceof Map<?, ?> msg) || msg.get("content") == null) return "";
        return msg.get("content").toString();
    }

    @SuppressWarnings("unchecked")
    private static String extractTextFromGeminiResponse(Map<String, Object> resp, ObjectMapper mapper) {
        if (resp == null) return "";
        Object candidatesObj = resp.get("candidates");
        if (!(candidatesObj instanceof List<?> candidates) || candidates.isEmpty()) return "";
        Object firstObj = candidates.get(0);
        if (!(firstObj instanceof Map<?, ?> first)) return "";
        Object contentObj = first.get("content");
        if (!(contentObj instanceof Map<?, ?> content)) return "";
        Object partsObj = content.get("parts");
        if (!(partsObj instanceof List<?> parts) || parts.isEmpty()) return "";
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

    public QueryPreprocessResult preprocess(String rawQuery) {
        long startNanos = System.nanoTime();
        String cleanQuery = rawQuery == null ? "" : rawQuery.trim();
        QueryLanguage lang = QueryLanguage.detect(cleanQuery);

        boolean geminiReady = enabled && !apiKey.isBlank() && geminiClient != null;
        boolean openAiReady = openAiClient != null;
        if (!geminiReady && !openAiReady) {
            return buildFallbackResult(cleanQuery, lang, 0, elapsedMs(startNanos), "NO_KEY_FALLBACK", 1.0, null);
        }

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

    private QueryPreprocessResult runAiWithLcsRetries(
            String cleanQuery,
            QueryLanguage lang,
            long startNanos,
            AtomicInteger retriesUsed
    ) {
        int maxAttempts = 1 + properties.aiMaxRetries();
        double lastLcs = 0.0;
        String lastError = null;
        boolean geminiReady = enabled && !apiKey.isBlank() && geminiClient != null;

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
                if (geminiReady) {
                    try {
                        rawJson = geminiClient.generateJson(prompt);
                    } catch (Exception geminiEx) {
                        if (openAiClient != null) {
                            usedModel = "openai:" + openAiModel;
                            rawJson = openAiClient.generateJson(prompt);
                        } else {
                            throw geminiEx;
                        }
                    }
                } else {
                    usedModel = "openai:" + openAiModel;
                    rawJson = openAiClient.generateJson(prompt);
                }

                String jsonText = stripCodeFences(rawJson);
                GeminiPayload payload = objectMapper.readValue(jsonText, GeminiPayload.class);
                List<TermClassification> terms = normalizeTerms(payload);
                if (terms.isEmpty()) {
                    lastError = "AI 回傳空的 terms";
                    continue;
                }

                String concat = String.join("", terms.stream().map(TermClassification::text).toList());
                lastLcs = computeLcsSimilarity(cleanQuery, concat);
                if (lastLcs >= properties.lcsThreshold()) {
                    boolean any3c = terms.stream().anyMatch(TermClassification::is3c);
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

        String fallbackStatus = lastLcs == 0.0 && lastError != null && !lastError.startsWith("LCS ")
                ? "ERROR_FALLBACK"
                : "LCS_RETRY_FALLBACK";
        return buildFallbackResult(cleanQuery, lang, retriesUsed.get(), elapsedMs(startNanos), fallbackStatus, lastLcs, lastError);
    }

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

        List<TermClassification> terms = new ArrayList<>(rawTokens.size());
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
        String joined = String.join(" ", terms.stream().map(TermClassification::text).toList()).trim();
        if (joined.isEmpty()) {
            joined = rawQuery;
        }

        boolean addedTopic = false;
        String topicTerm = null;
        String effectiveQuery = joined;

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

    /**
     * Character-level LCS similarity: LCS(a, b) / max(|a|, |b|), after stripping whitespace and lowercasing.
     */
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
            String kw = def.name().toLowerCase(Locale.ROOT);
            if (lowerText.contains(kw)) {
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
            if (firstNewline > 0) {
                t = t.substring(firstNewline + 1);
            }
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3);
            }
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
