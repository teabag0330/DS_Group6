package com.example.search;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordMatch;
import com.example.search.service.LcsSuggester;
import com.example.search.service.WordCounter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class BeatGoogleMergeFeaturesTest {

    private final SearchProperties props = new SearchProperties(10, 10, 20, 3, 3000, 5000, 6, 8.0);
    private final WordCounter wordCounter = new WordCounter(props);

    @Test
    void enforcesOneToFiveTopicCapAcrossSynonyms() {
        List<KeywordDefinition> keys = List.of(
                new KeywordDefinition("使用者查詢", "海溝", 8.0, false),
                new KeywordDefinition("品牌產品", "手機", 3.0, false),
                new KeywordDefinition("品牌產品", "phone", 3.0, true)
        );
        Set<String> queryTerms = Set.of("海溝");
        Set<String> topicTerms = Set.of("手機", "手机", "cellphone", "phone", "smartphone");

        // Query term appears once -> topic synonyms share max(5, 5*1) = 5 total body hits
        String text = "海溝 " + "手機 ".repeat(4) + "phone ".repeat(4);
        WordCounter.PageScoreSummary summary = wordCounter.scorePage("", text, keys, queryTerms, topicTerms);

        int topicEffectiveTotal = summary.matches().stream()
                .filter(m -> m.name().equals("手機") || m.name().equals("phone"))
                .mapToInt(KeywordMatch::effectiveCount)
                .sum();
        assertThat(topicEffectiveTotal).isEqualTo(5);
    }

    @Test
    void doesNotCapTopicTermWhenUserExplicitlySearchesIt() {
        List<KeywordDefinition> keys = List.of(
                new KeywordDefinition("使用者查詢", "手機", 3.0, false),
                new KeywordDefinition("關注面向", "散熱", 5.0, false)
        );
        Set<String> queryTerms = Set.of("手機");
        Set<String> topicTerms = Set.of("手機", "phone");

        String text = "散熱 散熱 " + "手機 ".repeat(9);
        WordCounter.PageScoreSummary summary = wordCounter.scorePage("", text, keys, queryTerms, topicTerms);

        KeywordMatch phoneMatch = summary.matches().stream()
                .filter(m -> m.name().equals("手機"))
                .findFirst()
                .orElseThrow();
        assertThat(phoneMatch.effectiveCount()).isEqualTo(9);
    }

    @Test
    void lcsSuggesterExtractsCrossSiteTitleTermsExcludingUserQuery() {
        List<String> titles = List.of(
                "台北101 跨年煙火 攻略",
                "台北101 跨年煙火 時間表",
                "2026 台北101 跨年煙火 交通",
                "台北101 觀景台 門票預約",
                "台北101 觀景台 開放時間",
                "台北101 觀景台 夜景心得"
        );
        List<String> hosts = List.of(
                "a.example.com", "b.example.com", "c.example.com",
                "d.example.com", "e.example.com", "f.example.com"
        );

        List<String> suggestions = LcsSuggester.suggest("台北101", titles, hosts, 5);
        assertThat(suggestions).containsExactlyInAnyOrder("跨年煙火", "觀景台");
    }

    @Test
    void lcsSuggesterAvoidsCuttingEnglishWords() {
        List<String> titles = List.of(
                "iPhone 16 Pro battery test",
                "iPhone 16 battery life review",
                "Best iPhone battery tips"
        );
        List<String> hosts = List.of("site1.com", "site2.com", "site3.com");

        List<String> suggestions = LcsSuggester.suggest("iPhone", titles, hosts, 5);
        assertThat(suggestions).containsExactly("battery");
    }
}
