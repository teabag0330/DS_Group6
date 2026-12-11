package com.example.search.phase3;

import com.example.search.model.Keyword;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.phase2.TavilySearchService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ============================================================================
 * 【Phase 3】單一網站爬樹與計分器（極簡 2 層 WebTree + 直白 parallelStream）
 * ============================================================================
 * 流程步驟：
 *   1. 主頁優先直接使用 Tavily 回傳的 raw_content（不用重抓、不受 403/429 影響）；若沒有才用 Jsoup 抓。
 *   2. 如果主頁抓失敗或本身是負分營銷頁，就不必往下爬子網頁。
 *   3. 否則用最簡單的 2 層 BFS 迴圈 + parallelStream() 同時抓子網頁（單頁 2000ms 超時自然控管時間）。
 *   4. 放進 WebTree 後，呼叫 calculatePostOrderScore(0.4) 算整站總分。
 */
@Service
public class SiteScoringService {
    public static final int SUBPAGE_MAX_DEPTH = 2;
    public static final int[] SUBPAGE_FAN_OUT = {2, 1};
    public static final int MAX_PAGES_PER_SITE = 5;
    public static final double DEPTH_DECAY = 0.4;

    private final JsoupPageFetcher pageFetcher;
    private final WordCounter wordCounter;

    public SiteScoringService(JsoupPageFetcher pageFetcher, WordCounter wordCounter) {
        this.pageFetcher = pageFetcher;
        this.wordCounter = wordCounter;
    }

    public WebTree buildAndScoreSite(
            TavilySearchService.Candidate candidate,
            List<Keyword.Definition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames
    ) {
        // Step 3.1：主頁優先吃 Tavily raw_content，沒有才呼叫 Jsoup
        JsoupPageFetcher.FetchedPage rootFetched;
        if (candidate.rawContent() != null && !candidate.rawContent().isBlank()) {
            String fullText = (candidate.title() + " " + candidate.rawContent()).replaceAll("\\s+", " ").trim();
            List<String> childLinks = pageFetcher.extractSameDomainLinksFromText(
                    candidate.rawContent(), candidate.url(), SUBPAGE_FAN_OUT[0]
            );
            rootFetched = new JsoupPageFetcher.FetchedPage(candidate.title(), fullText, childLinks, true, null);
        } else {
            rootFetched = pageFetcher.fetch(
                    candidate.url(), candidate.title(), candidate.snippet(), SUBPAGE_FAN_OUT[0]
            );
        }

        String resolvedTitle = (rootFetched.title() == null || rootFetched.title().isBlank())
                ? candidate.title() : rootFetched.title();

        WebPageResult rootResult = scoreSinglePage(
                candidate.url(), resolvedTitle, candidate.snippet(), rootFetched.plainText(),
                keywords, queryTermNames, topicTermNames, 0, rootFetched.fetched(), rootFetched.fetchError()
        );
        WebNode rootNode = new WebNode(rootResult);

        // Step 3.2：若主頁抓失敗、沒子連結，或是負分營銷頁 → 不再往下爬子網頁
        boolean skipSubpages = !rootFetched.fetched()
                || rootFetched.sameDomainChildUrls().isEmpty()
                || (rootResult.negativeDistinctCount() >= 2 && rootResult.pageScore() < 0);

        // Step 3.3：極簡 2 層 BFS 爬子網頁（用 parallelStream 平行抓取）
        if (!skipSubpages) {
            crawlTwoLayers(rootNode, candidate.url(), rootFetched.sameDomainChildUrls(),
                    keywords, queryTermNames, topicTermNames);
        }

        // Step 3.4：呼叫 WebTree 後序遍歷計算深度衰減總分（0.4^depth）
        WebTree tree = new WebTree(rootNode);
        tree.setSearchRank(candidate.searchRank());
        tree.calculatePostOrderScore(DEPTH_DECAY);
        return tree;
    }

    private void crawlTwoLayers(
            WebNode rootNode,
            String rootUrl,
            List<String> rootChildren,
            List<Keyword.Definition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames
    ) {
        Set<String> visited = new HashSet<>();
        visited.add(normalizeUrl(rootUrl));
        int totalPages = 1;

        List<FrontierItem> currentLevel = List.of(new FrontierItem(rootNode, rootChildren));

        for (int depth = 0; depth < SUBPAGE_MAX_DEPTH && !currentLevel.isEmpty() && totalPages < MAX_PAGES_PER_SITE; depth++) {
            int nextDepth = depth + 1;
            int parentFanOut = SUBPAGE_FAN_OUT[depth];
            int childFanOut = (nextDepth < SUBPAGE_MAX_DEPTH) ? SUBPAGE_FAN_OUT[nextDepth] : 0;

            // 挑出這一層不重複的子網頁清單
            List<ChildTask> tasks = new ArrayList<>();
            for (FrontierItem item : currentLevel) {
                int added = 0;
                for (String childUrl : item.childUrls()) {
                    if (added >= parentFanOut || totalPages >= MAX_PAGES_PER_SITE) break;
                    String norm = normalizeUrl(childUrl);
                    if (norm.isEmpty() || !visited.add(norm)) continue;
                    totalPages++;
                    added++;
                    tasks.add(new ChildTask(item.parent(), childUrl));
                }
            }
            if (tasks.isEmpty()) break;

            // 一行 parallelStream() 同時抓取這一層的子網頁
            List<FetchedChild> fetchedList = tasks.parallelStream()
                    .map(t -> new FetchedChild(t.parent(), t.url(),
                            pageFetcher.fetch(t.url(), t.url(), "", childFanOut)))
                    .toList();

            List<FrontierItem> nextLevel = new ArrayList<>();
            for (FetchedChild item : fetchedList) {
                JsoupPageFetcher.FetchedPage page = item.fetched();
                if (!page.fetched() || page.plainText() == null || page.plainText().isBlank()) continue;

                String title = (page.title() == null || page.title().isBlank()) ? item.url() : page.title();
                WebPageResult result = scoreSinglePage(
                        item.url(), title, "", page.plainText(),
                        keywords, queryTermNames, topicTermNames, nextDepth, page.fetched(), page.fetchError()
                );
                WebNode childNode = new WebNode(result);
                item.parent().addChild(childNode);

                if (!page.sameDomainChildUrls().isEmpty()) {
                    nextLevel.add(new FrontierItem(childNode, page.sameDomainChildUrls()));
                }
            }
            currentLevel = nextLevel;
        }
    }

    private WebPageResult scoreSinglePage(
            String url, String title, String snippet, String plainText,
            List<Keyword.Definition> keywords, Set<String> queryTermNames, Set<String> topicTermNames,
            int depth, boolean fetched, String fetchError
    ) {
        WordCounter.PageScoreSummary summary = wordCounter.scorePage(
                title, plainText, keywords, queryTermNames, topicTermNames
        );
        return new WebPageResult(
                url, title, snippet, plainText, summary.matches(), summary.pageScore(),
                depth, fetched, fetchError, summary.titleScore(),
                summary.hardware3cScore(), summary.hardware3cDistinctCount(),
                summary.negativeDistinctCount(), summary.marketingDiscount(),
                summary.queryCapTriggered(), summary.positiveCapTriggered()
        );
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase(Locale.ROOT);
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private record FrontierItem(WebNode parent, List<String> childUrls) {}
    private record ChildTask(WebNode parent, String url) {}
    private record FetchedChild(WebNode parent, String url, JsoupPageFetcher.FetchedPage fetched) {}
}
