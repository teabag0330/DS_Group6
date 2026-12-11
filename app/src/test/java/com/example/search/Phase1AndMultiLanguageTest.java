package com.example.search;

import com.example.search.config.KeywordCatalog;
import com.example.search.model.Keyword;
import com.example.search.phase1.OpenAiQueryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class Phase1AndMultiLanguageTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void loadsUnifiedKeywordsAndTopicsWithoutLanguageSplitting() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper);
        List<Keyword.Definition> all = catalog.getAllKeywords();

        assertThat(all).extracting(Keyword.Definition::name).contains("RAM", "散熱", "散热", "cooling", "battery test");
        assertThat(catalog.getTopicCapTerms()).contains("手機", "phone", "smartphone");
    }

    @Test
    void openAiSegmentsNon3cQueryAndAddsImplicitTopic() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper);
        OpenAiQueryService service = new OpenAiQueryService(
                catalog, objectMapper, true, "test-key",
                prompt -> """
                        {"terms":[{"text":"馬里亞納","is_3c":false},{"text":"海溝","is_3c":false}],"overall_is_3c":false,"focus_term":"馬里亞納"}
                        """,
                2000L
        );

        OpenAiQueryService.Result res = service.preprocess("馬里亞納海溝");
        assertThat(res.status()).isEqualTo("AI_OK");
        assertThat(res.overallIs3c()).isFalse();
        assertThat(res.focusTerm()).isEqualTo("馬里亞納");
        assertThat(res.effectiveQuery()).isEqualTo("手機 馬里亞納");
        assertThat(res.lcsScore()).isEqualTo(1.0);
    }

    @Test
    void lcsFailureRetriesAndFallsBackToRawQuery() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper);
        AtomicInteger calls = new AtomicInteger();
        OpenAiQueryService service = new OpenAiQueryService(
                catalog, objectMapper, true, "test-key",
                prompt -> {
                    calls.incrementAndGet();
                    return """
                            {"terms":[{"text":"完全無關的幻覺詞彙","is_3c":true}],"overall_is_3c":true}
                            """;
                },
                2000L
        );

        OpenAiQueryService.Result res = service.preprocess("筆電 散熱");
        assertThat(calls.get()).isEqualTo(3);
        assertThat(res.retryCount()).isEqualTo(2);
        assertThat(res.status()).isEqualTo("LCS_RETRY_FALLBACK");
        assertThat(res.termStrings()).containsExactly("筆電", "散熱");
    }

    @Test
    void timeoutFallsBackImmediatelyToRawInput() throws Exception {
        KeywordCatalog catalog = new KeywordCatalog(objectMapper);
        OpenAiQueryService service = new OpenAiQueryService(
                catalog, objectMapper, true, "test-key",
                prompt -> {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return "{}";
                },
                200L
        );

        OpenAiQueryService.Result res = service.preprocess("筆電 散熱");
        assertThat(res.status()).isEqualTo("TIMEOUT_FALLBACK");
        assertThat(res.termStrings()).containsExactly("筆電", "散熱");
    }
}
