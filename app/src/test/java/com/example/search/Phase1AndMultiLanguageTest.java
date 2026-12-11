package com.example.search;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.QueryLanguage;
import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.QueryPreprocessResult;
import com.example.search.service.GeminiQueryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class Phase1AndMultiLanguageTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SearchProperties props = new SearchProperties(
            10, 10, 10, 2, 3.0, 8.0,
            50.0, 250.0, 0.15, 5, 5, 5,
            3000, 5000, 6,
            250, 2, 2.0 / 3.0, 3, 15.0,
            3, List.of(3, 2, 1), 12, 0.5
    );

    @Test
    void detectsTraditionalSimplifiedAndEnglishQueries() {
        assertThat(QueryLanguage.detect("筆電 散熱 續航測試")).isEqualTo(QueryLanguage.ZH_TW);
        assertThat(QueryLanguage.detect("笔记本 散热 续航测试")).isEqualTo(QueryLanguage.ZH_CN);
        assertThat(QueryLanguage.detect("laptop cooling battery test")).isEqualTo(QueryLanguage.EN);
    }

    @Test
    void loadsUnifiedMultilingualKeywordsAndTopicsFromJson() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper, props);
        assertThat(catalog.getPrimaryTopicTerm(QueryLanguage.ZH_TW)).isEqualTo("手機");
        assertThat(catalog.getPrimaryTopicTerm(QueryLanguage.ZH_CN)).isEqualTo("手机");
        assertThat(catalog.getPrimaryTopicTerm(QueryLanguage.EN)).isEqualTo("cellphone");

        List<KeywordDefinition> enKeys = catalog.getKeywordsForLanguage(QueryLanguage.EN);
        assertThat(enKeys).extracting(KeywordDefinition::name).contains("RAM", "cooling", "battery test");
        assertThat(enKeys).extracting(KeywordDefinition::name).doesNotContain("散熱");
    }

    @Test
    void geminiSegmentsNon3cQueryAndAddsLanguageImplicitTopic() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper, props);
        GeminiQueryService service = new GeminiQueryService(
                props, catalog, objectMapper, true, "test-key",
                prompt -> """
                        {"terms":[{"text":"馬里亞納","is_3c":false},{"text":"海溝","is_3c":false}],"overall_is_3c":false}
                        """
        );

        QueryPreprocessResult res = service.preprocess("馬里亞納海溝");
        assertThat(res.status()).isEqualTo("AI_OK");
        assertThat(res.overallIs3c()).isFalse();
        assertThat(res.addedImplicitTopic()).isTrue();
        assertThat(res.implicitTopicTerm()).isEqualTo("手機");
        assertThat(res.effectiveQuery()).isEqualTo("手機 馬里亞納 海溝");
        assertThat(res.lcsScore()).isEqualTo(1.0);
        service.shutdown();
    }

    @Test
    void lcsFailureRetriesAndFallsBackToRawQuery() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper, props);
        AtomicInteger calls = new AtomicInteger();
        GeminiQueryService service = new GeminiQueryService(
                props, catalog, objectMapper, true, "test-key",
                prompt -> {
                    calls.incrementAndGet();
                    return """
                            {"terms":[{"text":"完全無關的幻覺詞彙","is_3c":true}],"overall_is_3c":true}
                            """;
                }
        );

        QueryPreprocessResult res = service.preprocess("筆電 散熱");
        assertThat(calls.get()).isEqualTo(3); // 1 initial + 2 retries
        assertThat(res.retryCount()).isEqualTo(2);
        assertThat(res.status()).isEqualTo("LCS_RETRY_FALLBACK");
        assertThat(res.termStrings()).containsExactly("筆電", "散熱");
        service.shutdown();
    }

    @Test
    void timeoutFallsBackImmediatelyToRawInput() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper, props);
        GeminiQueryService service = new GeminiQueryService(
                props, catalog, objectMapper, true, "test-key",
                prompt -> {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return "{}";
                }
        );

        QueryPreprocessResult res = service.preprocess("筆電 散熱");
        assertThat(res.status()).isEqualTo("TIMEOUT_FALLBACK");
        assertThat(res.termStrings()).containsExactly("筆電", "散熱");
        service.shutdown();
    }
}
