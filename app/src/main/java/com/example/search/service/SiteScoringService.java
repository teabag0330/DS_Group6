package com.example.search.service;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.SearchCandidate;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Builds and scores a multi-layer {@link WebTree} (Root depth 0 up to 3 layers of same-domain child pages)
 * using level-by-level parallel fetching, URL deduplication, per-site page caps, and depth decay.
 */
@Service
public class SiteScoringService {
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
        int maxDepth = properties.subpageMaxDepth();
        int maxPages = properties.maxPagesPerSite();
        int rootFanOut = properties.fanOutAtDepth(0);

        PageFetcher.FetchedPage rootFetched = pageFetcher.fetch(
                candidate.url(),
                candidate.title(),
                candidate.snippet(),
                rootFanOut
        );

        String resolvedTitle = rootFetched.title() == null || rootFetched.title().isBlank()
                ? candidate.title()
                : rootFetched.title();
        String resolvedDate = firstNonBlank(candidate.publishedDate(), rootFetched.publishedDate());

        WebPageResult rootResult = scoreSinglePage(
                candidate.url(),
                resolvedTitle,
                candidate.snippet(),
                rootFetched.plainText(),
                keywords,
                queryTermNames,
                0,
                rootFetched.fetched(),
                rootFetched.fetchError(),
                resolvedDate
        );
        WebNode rootNode = new WebNode(rootResult);

        Set<String> visitedUrls = new HashSet<>();
        visitedUrls.add(normalizeUrl(candidate.url()));
        AtomicInteger pageCount = new AtomicInteger(1);

        List<FrontierItem> currentFrontier = new ArrayList<>();
        currentFrontier.add(new FrontierItem(rootNode, rootFetched.sameDomainChildUrls()));

        for (int depth = 0; depth < maxDepth && !currentFrontier.isEmpty() && pageCount.get() < maxPages; depth++) {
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
                    PageFetcher.FetchedPage fetched = pageFetcher.fetch(task.url(), task.url(), "", childFanOut);
                    return new FetchedChildResult(task.parent(), task.url(), fetched);
                }, subpageExecutor));
            }

            List<FrontierItem> nextFrontier = new ArrayList<>();
            for (CompletableFuture<FetchedChildResult> future : futures) {
                FetchedChildResult res = future.join();
                PageFetcher.FetchedPage childFetched = res.fetched();
                if (childFetched.plainText() == null || childFetched.plainText().isBlank()) {
                    continue;
                }
                if (resolvedDate == null && childFetched.publishedDate() != null && !childFetched.publishedDate().isBlank()) {
                    resolvedDate = childFetched.publishedDate();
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
                        nextDepth,
                        childFetched.fetched(),
                        childFetched.fetchError(),
                        childFetched.publishedDate()
                );
                WebNode childNode = new WebNode(childResult);
                res.parent().addChild(childNode);
                if (!childFetched.sameDomainChildUrls().isEmpty()) {
                    nextFrontier.add(new FrontierItem(childNode, childFetched.sameDomainChildUrls()));
                }
            }
            currentFrontier = nextFrontier;
        }

        WebTree tree = new WebTree(rootNode);
        tree.setSearchRank(candidate.searchRank());
        tree.setPublishedDate(resolvedDate);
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
            int depth,
            boolean fetched,
            String fetchError,
            String publishedDate
    ) {
        WordCounter.PageScoreSummary summary = wordCounter.scorePage(title, plainText, keywords, queryTermNames);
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
                publishedDate,
                summary.titleScore(),
                summary.default3cScore(),
                summary.default3cDistinctCount(),
                summary.hardware3cScore(),
                summary.hardware3cDistinctCount(),
                summary.positiveCount(),
                summary.negativeCount(),
                summary.queryCapTriggered(),
                summary.scoreCapTriggered(),
                summary.matchedQueryTerms()
        );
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

    private static String firstNonBlank(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) return primary.trim();
        if (secondary != null && !secondary.isBlank()) return secondary.trim();
        return null;
    }

    @PreDestroy
    public void shutdown() {
        subpageExecutor.shutdownNow();
    }

    private record FrontierItem(WebNode parent, List<String> childUrls) {}
    private record ChildTask(WebNode parent, String url) {}
    private record FetchedChildResult(WebNode parent, String url, PageFetcher.FetchedPage fetched) {}
}
