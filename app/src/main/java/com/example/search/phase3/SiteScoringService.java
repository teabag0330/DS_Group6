package com.example.search.phase3;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.SearchCandidate;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ============================================================================
 * 【Phase 3】單一網站爬樹與計分器（建立 2 層 WebTree）
 * ============================================================================
 * 流程步驟：
 *   1. 抓取第 0 層主頁（root），用 WordCounter 算出主頁分數。
 *   2. 如果主頁抓失敗（例如 403/429）或明顯是負分營銷頁，直接跳過子網頁，不浪費時間。
 *   3. 否則在 2800ms 時間預算內，用 BFS 一層一層往下爬最多 2 層同網站子網頁（同時去重）。
 *   4. 全部建進 WebTree 後，呼叫 WebTree.calculatePostOrderScore(0.4) 用後序遍歷算出整棵樹總分。
 */
@Service
public class SiteScoringService {
    private static final long SUBPAGE_BUDGET_MS = 2800L; // 單一網站所有子網頁的總等待上限

    private final PageFetcher pageFetcher;
    private final WordCounter wordCounter;
    private final SearchProperties properties;
    private final ExecutorService subpageExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public SiteScoringService(PageFetcher pageFetcher, WordCounter wordCounter, SearchProperties properties) {
        this.pageFetcher = pageFetcher;
        this.wordCounter = wordCounter;
        this.properties = properties;
    }

    public WebTree buildAndScoreSite(SearchCandidate candidate, List<KeywordDefinition> keywords) {
        return buildAndScoreSite(candidate, keywords, Set.of(), Set.of(), ConcurrentHashMap.newKeySet());
    }

    public WebTree buildAndScoreSite(
            SearchCandidate candidate,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames
    ) {
        return buildAndScoreSite(candidate, keywords, queryTermNames, Set.of(), ConcurrentHashMap.newKeySet());
    }

    public WebTree buildAndScoreSite(
            SearchCandidate candidate,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames
    ) {
        return buildAndScoreSite(candidate, keywords, queryTermNames, topicTermNames, ConcurrentHashMap.newKeySet());
    }

    /**
     * 【Phase 3 主入口】為一個候選網站建立 WebTree 並完成計分
     */
    public WebTree buildAndScoreSite(
            SearchCandidate candidate,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames,
            Set<String> blockedHosts
    ) {
        int maxDepth = properties.subpageMaxDepth();
        int maxPages = properties.maxPagesPerSite();
        int rootFanOut = properties.fanOutAtDepth(0);

        // Step 3.1：抓取並計算第 0 層（根網頁）分數
        PageFetcher.FetchedPage rootFetched = fetchWithHostCache(
                candidate.url(), candidate.title(), candidate.snippet(), rootFanOut, blockedHosts
        );
        String resolvedTitle = (rootFetched.title() == null || rootFetched.title().isBlank())
                ? candidate.title()
                : rootFetched.title();

        WebPageResult rootResult = scoreSinglePage(
                candidate.url(), resolvedTitle, candidate.snippet(), rootFetched.plainText(),
                keywords, queryTermNames, topicTermNames, 0, rootFetched.fetched(), rootFetched.fetchError()
        );
        WebNode rootNode = new WebNode(rootResult);

        // Step 3.2：如果根網頁抓不到、沒子連結，或已經是負分營銷頁 → 不必往下爬子網頁
        boolean skipSubpages = !rootFetched.fetched()
                || rootFetched.sameDomainChildUrls().isEmpty()
                || (rootResult.negativeDistinctCount() >= 2 && rootResult.pageScore() < 0);

        // Step 3.3：用 BFS 一層一層爬子網頁（第 1 層 → 第 2 層）
        if (!skipSubpages && maxDepth > 0 && maxPages > 1) {
            crawlSubpagesBfs(rootNode, candidate.url(), rootFetched.sameDomainChildUrls(),
                    keywords, queryTermNames, topicTermNames, blockedHosts, maxDepth, maxPages);
        }

        // Step 3.4：呼叫核心資料結構 WebTree，以後序遍歷加總各層分數（深度衰減 0.4^depth）
        WebTree tree = new WebTree(rootNode);
        tree.setSearchRank(candidate.searchRank());
        tree.calculatePostOrderScore(properties.depthDecay());
        return tree;
    }

    /** 一層一層平行抓取同網站子網頁，超過時間預算就直接停止 */
    private void crawlSubpagesBfs(
            WebNode rootNode,
            String rootUrl,
            List<String> rootChildren,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames,
            Set<String> blockedHosts,
            int maxDepth,
            int maxPages
    ) {
        Set<String> visitedUrls = new HashSet<>();
        visitedUrls.add(normalizeUrl(rootUrl));
        AtomicInteger pageCount = new AtomicInteger(1);

        List<FrontierItem> currentLevel = new ArrayList<>();
        currentLevel.add(new FrontierItem(rootNode, rootChildren));

        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SUBPAGE_BUDGET_MS);

        for (int depth = 0; depth < maxDepth && !currentLevel.isEmpty() && pageCount.get() < maxPages; depth++) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 100L) {
                break; // 時間預算用完就提早結束，不拖慢整個搜尋
            }

            int nextDepth = depth + 1;
            int childFanOut = properties.fanOutAtDepth(nextDepth);

            // 收集這一層要抓的所有子網頁（去重 + 限制頁數）
            List<ChildTask> tasks = new ArrayList<>();
            for (FrontierItem item : currentLevel) {
                int parentCap = properties.fanOutAtDepth(depth);
                int added = 0;
                for (String childUrl : item.childUrls()) {
                    if (added >= parentCap || pageCount.get() >= maxPages) break;
                    String normalized = normalizeUrl(childUrl);
                    if (normalized.isEmpty() || !visitedUrls.add(normalized)) continue;
                    pageCount.incrementAndGet();
                    added++;
                    tasks.add(new ChildTask(item.parent(), childUrl));
                }
            }
            if (tasks.isEmpty()) break;

            // 用 Virtual Threads 同時抓取這一層的所有子網頁
            List<CompletableFuture<FetchedChildResult>> futures = new ArrayList<>();
            for (ChildTask task : tasks) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    PageFetcher.FetchedPage fetched = fetchWithHostCache(
                            task.url(), task.url(), "", childFanOut, blockedHosts
                    );
                    return new FetchedChildResult(task.parent(), task.url(), fetched);
                }, subpageExecutor));
            }

            try {
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                        .get(remainingMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ignored) {
                // 逾時或部分失敗：只收已經抓完的子網頁
            }

            // 把抓成功的子網頁計分並掛到父節點底下
            List<FrontierItem> nextLevel = new ArrayList<>();
            for (CompletableFuture<FetchedChildResult> future : futures) {
                if (!future.isDone() || future.isCompletedExceptionally()) {
                    future.cancel(true);
                    continue;
                }
                FetchedChildResult res = future.join();
                PageFetcher.FetchedPage childFetched = res.fetched();
                if (!childFetched.fetched() || childFetched.plainText() == null || childFetched.plainText().isBlank()) {
                    continue;
                }
                String childTitle = (childFetched.title() == null || childFetched.title().isBlank())
                        ? res.url()
                        : childFetched.title();

                WebPageResult childResult = scoreSinglePage(
                        res.url(), childTitle, "", childFetched.plainText(),
                        keywords, queryTermNames, topicTermNames, nextDepth,
                        childFetched.fetched(), childFetched.fetchError()
                );
                WebNode childNode = new WebNode(childResult);
                res.parent().addChild(childNode);

                if (!childFetched.sameDomainChildUrls().isEmpty()) {
                    nextLevel.add(new FrontierItem(childNode, childFetched.sameDomainChildUrls()));
                }
            }
            currentLevel = nextLevel;
        }
    }

    private WebPageResult scoreSinglePage(
            String url,
            String title,
            String snippet,
            String plainText,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames,
            int depth,
            boolean fetched,
            String fetchError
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

    /** 如果這個網域在本次搜尋中已經回傳過 403/429，就直接略過連線改用摘要 */
    private PageFetcher.FetchedPage fetchWithHostCache(
            String url,
            String fallbackTitle,
            String fallbackSnippet,
            int maxChildLinks,
            Set<String> blockedHosts
    ) {
        String host = extractHost(url);
        if (host != null && blockedHosts != null && blockedHosts.contains(host)) {
            String fallback = ((fallbackTitle == null ? "" : fallbackTitle) + " "
                    + (fallbackSnippet == null ? "" : fallbackSnippet)).trim();
            return new PageFetcher.FetchedPage(fallbackTitle, fallback, List.of(), false, "已略過（同網域 403/429 限制）");
        }
        PageFetcher.FetchedPage result = pageFetcher.fetch(url, fallbackTitle, fallbackSnippet, maxChildLinks);
        if (!result.fetched() && host != null && blockedHosts != null && isRateOrBlockError(result.fetchError())) {
            blockedHosts.add(host);
        }
        return result;
    }

    private static boolean isRateOrBlockError(String error) {
        return error != null && (error.contains("Status=403") || error.contains("Status=429"));
    }

    private static String extractHost(String url) {
        if (url == null) return null;
        try {
            String h = URI.create(url).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase(Locale.ROOT);
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    @PreDestroy
    public void shutdown() {
        subpageExecutor.shutdownNow();
    }

    private record FrontierItem(WebNode parent, List<String> childUrls) {}
    private record ChildTask(WebNode parent, String url) {}
    private record FetchedChildResult(WebNode parent, String url, PageFetcher.FetchedPage fetched) {}
}
