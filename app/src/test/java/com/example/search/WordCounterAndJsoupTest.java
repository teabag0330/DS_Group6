package com.example.search;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordMatch;
import com.example.search.service.JsoupPageFetcher;
import com.example.search.service.PageFetcher;
import com.example.search.service.WordCounter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WordCounterAndJsoupTest {

    private final SearchProperties props = new SearchProperties(10, 10, 10, 3, 3000, 5000, 6, 8.0);
    private final WordCounter wordCounter = new WordCounter(props);
    private final JsoupPageFetcher fetcher = new JsoupPageFetcher(props);

    @Test
    void stripsCssAndScriptsAndExtractsSameDomainSublinksOnly() {
        String html = """
                <html>
                  <head>
                    <title>筆電評測首頁</title>
                    <style>.card { margin: 10mm; }</style>
                    <script>var wh = "what";</script>
                  </head>
                  <body>
                    <p>實測厚度 15mm，無其他字。</p>
                    <a href="/review/thermal">散熱頁</a>
                    <a href="https://example.com/review/battery#top">續航頁</a>
                    <a href="https://example.com/photo.jpg">圖片</a>
                    <a href="https://other-site.com/ads">外部廣告</a>
                  </body>
                </html>
                """;

        PageFetcher.FetchedPage parsed = fetcher.parseHtml(html, "https://example.com/review", 5);
        assertThat(parsed.sameDomainChildUrls()).containsExactly(
                "https://example.com/review/thermal",
                "https://example.com/review/battery"
        );

        List<KeywordMatch> matches = wordCounter.countMatches(parsed.plainText(), List.of(
                new KeywordDefinition("參數", "mm", 2.0, true),
                new KeywordDefinition("參數", "Wh", 2.0, true)
        ));
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).name()).isEqualTo("mm");
        assertThat(matches.get(0).count()).isEqualTo(1);
    }

    @Test
    void capsPerKeywordCountToPreventLongArticleInflation() {
        String repeated = "散熱 ".repeat(25);
        List<KeywordMatch> matches = wordCounter.countMatches(repeated, List.of(
                new KeywordDefinition("關注面向", "散熱", 5.0, false)
        ));
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).count()).isEqualTo(25);
        assertThat(matches.get(0).effectiveCount()).isEqualTo(10);
        assertThat(matches.get(0).score()).isEqualTo(50.0);
    }
}
