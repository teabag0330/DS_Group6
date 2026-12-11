package com.example.search;

import com.example.search.model.Keyword;
import com.example.search.model.WebTree;
import com.example.search.phase2.TavilySearchService;
import com.example.search.phase3.JsoupPageFetcher;
import com.example.search.phase3.SiteScoringService;
import com.example.search.phase3.WordCounter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class WordCounterAndJsoupTest {

    private final WordCounter wordCounter = new WordCounter();
    private final JsoupPageFetcher fetcher = new JsoupPageFetcher();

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

        JsoupPageFetcher.FetchedPage parsed = fetcher.parseHtml(html, "https://example.com/review", 5);
        assertThat(parsed.sameDomainChildUrls()).containsExactly(
                "https://example.com/review/thermal",
                "https://example.com/review/battery"
        );

        List<Keyword.Match> matches = wordCounter.countMatches(parsed.plainText(), List.of(
                new Keyword.Definition("參數", "mm", 2.0, true),
                new Keyword.Definition("參數", "Wh", 2.0, true)
        ));
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).name()).isEqualTo("mm");
        assertThat(matches.get(0).count()).isEqualTo(1);
    }

    @Test
    void capsPerKeywordCountToPreventLongArticleInflation() {
        String repeated = "散熱 ".repeat(25);
        List<Keyword.Match> matches = wordCounter.countMatches(repeated, List.of(
                new Keyword.Definition("關注面向", "散熱", 5.0, false)
        ));
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).count()).isEqualTo(25);
        assertThat(matches.get(0).effectiveCount()).isEqualTo(10);
        assertThat(matches.get(0).score()).isEqualTo(50.0);
    }

    @Test
    void enforcesFiveToOneCapAndMarketingDiscountBeatsListicleSpam() {
        List<Keyword.Definition> keys = List.of(
                new Keyword.Definition("關注面向", "散熱", 5.0, false),
                new Keyword.Definition("關注面向", "續航", 5.0, false),
                new Keyword.Definition("關注面向", "處理器", 5.0, false),
                new Keyword.Definition("關注面向", "顯示卡", 5.0, false),
                new Keyword.Definition("關注面向", "記憶體", 5.0, false),
                new Keyword.Definition("關注面向", "色域", 5.0, false),
                new Keyword.Definition("真實心得", "心得", 5.0, false),
                new Keyword.Definition("農場導購", "排行榜", -5.0, false),
                new Keyword.Definition("農場導購", "好物推薦", -6.0, false),
                new Keyword.Definition("交易引導", "酷澎", -5.0, false),
                new Keyword.Definition("交易引導", "momo購物", -5.0, false)
        );

        String listicleText = ("散熱 續航 處理器 顯示卡 記憶體 色域 ").repeat(10) + "排行榜 好物推薦 酷澎 momo購物";
        WordCounter.PageScoreSummary listicle = wordCounter.scorePage("筆電排行榜", listicleText, keys, Set.of());

        String cleanReviewText = ("散熱 續航 處理器 心得 ").repeat(10);
        WordCounter.PageScoreSummary cleanReview = wordCounter.scorePage("筆電使用心得", cleanReviewText, keys, Set.of());

        assertThat(listicle.positiveCapTriggered()).isTrue();
        assertThat(listicle.marketingDiscount()).isCloseTo(0.40, within(1e-6));
        assertThat(cleanReview.marketingDiscount()).isEqualTo(1.0);
        assertThat(cleanReview.pageScore()).isGreaterThan(listicle.pageScore());
    }

    @Test
    void crawlsTwoSubpageLayersWithDepthDecayAndDeduplication() {
        Map<String, JsoupPageFetcher.FetchedPage> pages = Map.of(
                "https://site.test/root", new JsoupPageFetcher.FetchedPage("Root", "散熱", List.of("https://site.test/l1")),
                "https://site.test/l1", new JsoupPageFetcher.FetchedPage("L1", "散熱", List.of("https://site.test/l2", "https://site.test/root")),
                "https://site.test/l2", new JsoupPageFetcher.FetchedPage("L2", "散熱", List.of("https://site.test/l3")),
                "https://site.test/l3", new JsoupPageFetcher.FetchedPage("L3", "散熱", List.of())
        );
        JsoupPageFetcher stubFetcher = new JsoupPageFetcher() {
            @Override
            public FetchedPage fetch(String url, String title, String snippet, int maxLinks) {
                return pages.get(url);
            }
        };
        SiteScoringService service = new SiteScoringService(stubFetcher, wordCounter);

        WebTree tree = service.buildAndScoreSite(
                new TavilySearchService.Candidate("Root", "https://site.test/root", "", "", 1),
                List.of(new Keyword.Definition("關注面向", "散熱", 8.0, false)),
                Set.of(),
                Set.of()
        );

        assertThat(tree.getAllSubpageNodes()).hasSize(2);
        assertThat(tree.getAllSubpageNodes()).extracting(n -> n.getDepth()).containsExactly(1, 2);
        // 8.0 * 1 + 8.0 * 0.4 + 8.0 * 0.16 = 12.48
        assertThat(tree.getTotalScore()).isCloseTo(12.48, within(1e-6));
    }

    @Test
    void usesTavilyRawContentDirectlyForRootAndExtractsSameDomainLinks() {
        JsoupPageFetcher stubFetcher = new JsoupPageFetcher() {
            @Override
            public FetchedPage fetch(String url, String title, String snippet, int maxLinks) {
                if ("https://site.test/child1".equals(url)) {
                    return new FetchedPage("Child1", "續航 續航", List.of());
                }
                throw new AssertionError("Should not call Jsoup on root when raw_content is present: " + url);
            }
        };
        SiteScoringService service = new SiteScoringService(stubFetcher, wordCounter);

        String rawContent = "這篇深入分析 散熱 與 均溫板 表現。更多細節請看 https://site.test/child1 與外部 https://other.test/ads";
        WebTree tree = service.buildAndScoreSite(
                new TavilySearchService.Candidate("Root", "https://site.test/root", "snippet", rawContent, 1),
                List.of(
                        new Keyword.Definition("關注面向", "散熱", 5.0, false),
                        new Keyword.Definition("關注面向", "續航", 5.0, false)
                ),
                Set.of(),
                Set.of()
        );

        assertThat(tree.getRoot().getPage().fetched()).isTrue();
        assertThat(tree.getAllSubpageNodes()).hasSize(1);
        assertThat(tree.getTotalScore()).isCloseTo(5.0 + 10.0 * 0.4, within(1e-6));
    }
}
