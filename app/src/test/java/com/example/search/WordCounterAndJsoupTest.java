package com.example.search;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordMatch;
import com.example.search.model.SearchCandidate;
import com.example.search.model.WebTree;
import com.example.search.service.JsoupPageFetcher;
import com.example.search.service.PageFetcher;
import com.example.search.service.SiteScoringService;
import com.example.search.service.WordCounter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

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
                    <meta property="article:published_time" content="2026-10-15T08:00:00Z">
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
        assertThat(parsed.publishedDate()).isEqualTo("2026-10-15T08:00:00Z");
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

    @Test
    void enforcesFiveToOneCapAndMarketingDiscountBeatsListicleSpam() {
        List<KeywordDefinition> keys = List.of(
                new KeywordDefinition("關注面向", "散熱", 5.0, false),
                new KeywordDefinition("關注面向", "續航", 5.0, false),
                new KeywordDefinition("關注面向", "處理器", 5.0, false),
                new KeywordDefinition("關注面向", "顯示卡", 5.0, false),
                new KeywordDefinition("關注面向", "記憶體", 5.0, false),
                new KeywordDefinition("關注面向", "色域", 5.0, false),
                new KeywordDefinition("真實心得", "心得", 5.0, false),
                new KeywordDefinition("農場導購", "排行榜", -5.0, false),
                new KeywordDefinition("農場導購", "好物推薦", -6.0, false),
                new KeywordDefinition("交易引導", "酷澎", -5.0, false),
                new KeywordDefinition("交易引導", "momo購物", -5.0, false)
        );

        // Listicle hits 6 positive keywords * 10 = 300 (>250 soft cap -> 255), PLUS 4 marketing terms
        String listicleText = ("散熱 續航 處理器 顯示卡 記憶體 色域 ").repeat(10)
                + "排行榜 好物推薦 酷澎 momo購物";
        WordCounter.PageScoreSummary listicle = wordCounter.scorePage("筆電排行榜", listicleText, keys, Set.of());

        // Clean honest review hits 4 positive keywords * 10 = 200 and ZERO marketing terms
        String cleanReviewText = ("散熱 續航 處理器 心得 ").repeat(10);
        WordCounter.PageScoreSummary cleanReview = wordCounter.scorePage("筆電使用心得", cleanReviewText, keys, Set.of());

        assertThat(listicle.positiveCapTriggered()).isTrue();
        assertThat(listicle.marketingDiscount()).isCloseTo(0.40, within(1e-6));
        assertThat(cleanReview.marketingDiscount()).isEqualTo(1.0);
        assertThat(cleanReview.pageScore()).isGreaterThan(listicle.pageScore());
    }

    @Test
    void crawlsThreeSubpageLayersWithDepthDecayAndDeduplication() {
        Map<String, PageFetcher.FetchedPage> pages = Map.of(
                "https://site.test/root", new PageFetcher.FetchedPage("Root", "散熱", List.of("https://site.test/l1")),
                "https://site.test/l1", new PageFetcher.FetchedPage("L1", "散熱", List.of("https://site.test/l2", "https://site.test/root")),
                "https://site.test/l2", new PageFetcher.FetchedPage("L2", "散熱", List.of("https://site.test/l3")),
                "https://site.test/l3", new PageFetcher.FetchedPage("L3", "散熱", List.of("https://site.test/l4")),
                "https://site.test/l4", new PageFetcher.FetchedPage("L4", "散熱", List.of())
        );
        PageFetcher stubFetcher = (url, title, snippet, maxLinks) -> pages.get(url);
        SiteScoringService service = new SiteScoringService(stubFetcher, wordCounter, props);

        WebTree tree = service.buildAndScoreSite(
                new SearchCandidate("Root", "https://site.test/root", "", 1, "2026-11-01"),
                List.of(new KeywordDefinition("關注面向", "散熱", 8.0, false)),
                Set.of()
        );

        assertThat(tree.getAllSubpageNodes()).hasSize(3);
        assertThat(tree.getAllSubpageNodes()).extracting(n -> n.getDepth()).containsExactly(1, 2, 3);
        assertThat(tree.getTotalScore()).isCloseTo(15.0, within(1e-6));
        service.shutdown();
    }
}
