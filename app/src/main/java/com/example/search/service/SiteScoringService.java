package com.example.search.service;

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
 * Builds and scores a multi-layer {@link WebTree} (Root depth 0 up to 3 layers of same-domain child pages)
 * using level-by-level parallel fetching, per-search blocked-host short-circuiting (403/429),
 * bounded subpage crawl deadline, URL deduplication, per-site page caps, and depth decay.
 */
@Service
public class SiteScoringService {
    private static final long SUBPAGE_BUDGET_MS = 2800L;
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
        return buildAndScoreSite(candidate, keywords, Set.of());
    }

    public WebTree buildAndScoreSite(
            SearchCandidate candidate,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames
    ) {
        return buildAndScoreSite(candidate, keywords, queryTermNames, Set.of());
    }

    public WebTree buildAndScoreSite(
            SearchCandidate candidate,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames
    ) {
        return buildAndScoreSite(candidate, keywords, queryTermNames, topicTermNames, ConcurrentHashMap.newKeySet());
    }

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

        PageFetcher.FetchedPage rootFetched = fetchWithHostCache(
                candidate.url(), candidate.title(), candidate.snippet(), rootFanOut, blockedHosts
        );

        String resolvedTitle = rootFetched.title() == null || rootFetched.title().isBlank()
                ? candidate.title()
                : rootFetched.title();

        WebPageResult rootResult = scoreSinglePage(
                candidate.url(),
                resolvedTitle,
                candidate.snippet(),
                rootFetched.plainText(),
                keywords,
                queryTermNames,
                topicTermNames,
                0,
                rootFetched.fetched(),
                rootFetched.fetchError()
        );
        WebNode rootNode = new WebNode(rootResult);

        // Skip subpage crawl when root fetch failed or root is clearly marketing spam
        boolean skipSubpages = !rootFetched.fetched()
                || rootFetched.sameDomainChildUrls().isEmpty()
                || (rootResult.negativeDistinctCount() >= 2 && rootResult.pageScore() < 0);

        if (!skipSubpages && maxDepth > 0 && maxPages > 1) {
            Set<String> visitedUrls = new HashSet<>();
            visitedUrls.add(normalizeUrl(candidate.url()));
            AtomicInteger pageCount = new AtomicInteger(1);

            List<FrontierItem> currentFrontier = new ArrayList<>();
            currentFrontier.add(new FrontierItem(rootNode, rootFetched.sameDomainChildUrls()));

            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SUBPAGE_BUDGET_MS);

            for (int depth = 0; depth < maxDepth && !currentFrontier.isEmpty() && pageCount.get() < maxPages; depth++) {
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remainingMs <= 100L) {
                    break;
                }

                int nextDepth = depth + 1;
                int childFanOut = properties.fanOutAtDepth(nextDepth);
                List<ChildTask> tasks = new ArrayList<>();

                for (FrontierItem item : currentFrontier) {
                    int parentCap = properties.fanOutAtDepth(depth);
                    int addedForParent = 0;
                    for (String childUrl : item.childUrls()) {
                        if (addedForParent >= parentCap || pageCount.get() >= maxPages) {
                            break;
                        }
                        String normalized = normalizeUrl(childUrl);
                        if (normalized.isEmpty() || !visitedUrls.add(normalized)) {
                            continue;
                        }
                        pageCount.incrementAndGet();
                        addedForParent++;
                        tasks.add(new ChildTask(item.parent(), childUrl));
                    }
                }

                if (tasks.isEmpty()) {
                    break;
                }

                List<CompletableFuture<FetchedChildResult>> futures = new ArrayList<>(tasks.size());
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
                    // Timeout or individual failure: collect whichever subpages completed in time
                }

                List<FrontierItem> nextFrontier = new ArrayList<>();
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
                    String childTitle = childFetched.title() == null || childFetched.title().isBlank()
                            ? res.url()
                            : childFetched.title();
                    WebPageResult childResult = scoreSinglePage(
                            res.url(),
                            childTitle,
                            "",
                            childFetched.plainText(),
                            keywords,
                            queryTermNames,
                            topicTermNames,
                            nextDepth,
                            childFetched.fetched(),
                            childFetched.fetchError()
                    );
                    WebNode childNode = new WebNode(childResult);
                    res.parent().addChild(childNode);
                    if (!childFetched.sameDomainChildUrls().isEmpty()) {
                        nextFrontier.add(new FrontierItem(childNode, childFetched.sameDomainChildUrls()));
                    }
                }
                currentFrontier = nextFrontier;
            }
        }

        WebTree tree = new WebTree(rootNode);
        tree.setSearchRank(candidate.searchRank());
        tree.calculatePostOrderScore(properties.depthDecay());
        return tree;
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
                url,
                title,
                snippet,
                plainText,
                summary.matches(),
                summary.pageScore(),
                depth,
                fetched,
                fetchError,
                summary.titleScore(),
                summary.hardware3cScore(),
                summary.hardware3cDistinctCount(),
                summary.negativeDistinctCount(),
                summary.marketingDiscount(),
                summary.queryCapTriggered(),
                summary.positiveCapTriggered()
        );
    }

    private PageFetcher.FetchedPage fetchWithHostCache(
            String url,
            String fallbackTitle,
            String fallbackSnippet,
            int maxChildLinks,
            Set<String> blockedHosts
    ) {
        String host = extractHost(url);
        if (host != null && blockedHosts != null && blockedHosts.contains(host)) {
            String fallback = ((fallbackTitle == null ? "" : fallbackTitle) + " " + (fallbackSnippet == null ? "" : fallbackSnippet)).trim();
            return new PageFetcher.FetchedPage(fallbackTitle, fallback, List.of(), false, "已略過（同網域 403/429 限制）");
        }
        PageFetcher.FetchedPage result = pageFetcher.fetch(url, fallbackTitle, fallbackSnippet, maxChildLinks);
        if (!result.fetched() && host != null && blockedHosts != null && isRateOrBlockError(result.fetchError())) {
            blockedHosts.add(host);
        }
        return result;
    }

    private static boolean isRateOrBlockError(String error) {
        if (error == null) return false;
        return error.contains("Status=403") || error.contains("Status=429");
    }

    private static String extractHost(String url) {
        if (url == null || url.startsWith("mock://")) return null;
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
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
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
