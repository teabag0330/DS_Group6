package com.example.search.service;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.SearchCandidate;
import com.example.search.model.SearchResponse;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.provider.SearchProvider;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main orchestrator: selects active SearchProvider (Tavily or Mock fallback),
 * runs parallel Stage 2 site scoring, extracts Top-K via MaxHeap, and derives Stage 4 keywords.
 */
@Service
public class SearchOrchestrator {
    private final List<SearchProvider> providers;
    private final KeywordCatalog keywordCatalog;
    private final SiteScoringService siteScoringService;
    private final RankingService rankingService;
    private final KeywordDeriver keywordDeriver;
    private final SearchProperties properties;
    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    public SearchOrchestrator(
            List<SearchProvider> providers,
            KeywordCatalog keywordCatalog,
            SiteScoringService siteScoringService,
            RankingService rankingService,
            KeywordDeriver keywordDeriver,
            SearchProperties properties
    ) {
        this.providers = providers;
        this.keywordCatalog = keywordCatalog;
        this.siteScoringService = siteScoringService;
        this.rankingService = rankingService;
        this.keywordDeriver = keywordDeriver;
        this.properties = properties;
    }

    public SearchProvider resolveActiveProvider() {
        return providers.stream()
                .filter(SearchProvider::isAvailable)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No SearchProvider available"));
    }

    public SearchResponse search(String query, Integer requestedTopK) {
        SearchProvider provider = resolveActiveProvider();
        int topK = requestedTopK == null
                ? properties.topK()
                : Math.max(1, Math.min(requestedTopK, 20));

        List<KeywordDefinition> keywords = keywordCatalog.buildKeywordsForQuery(query);
        List<SearchCandidate> candidates = provider.search(query, properties.maxResults());

        List<CompletableFuture<WebTree>> futures = new ArrayList<>(candidates.size());
        for (SearchCandidate candidate : candidates) {
            futures.add(CompletableFuture.supplyAsync(
                    () -> siteScoringService.buildAndScoreSite(candidate, keywords),
                    executor
            ));
        }

        List<WebTree> trees = futures.stream().map(CompletableFuture::join).toList();
        List<WebTree> rankedTrees = rankingService.rank(trees, topK);
        List<String> derived = keywordDeriver.derive(rankedTrees, query);

        List<SearchResponse.RankedSiteResult> results = new ArrayList<>(rankedTrees.size());
        for (int i = 0; i < rankedTrees.size(); i++) {
            WebTree tree = rankedTrees.get(i);
            WebPageResult root = tree.getRoot().getPage();
            List<SearchResponse.SubpageSummary> subpages = tree.getChildPages().stream()
                    .map(p -> new SearchResponse.SubpageSummary(p.title(), p.url(), p.pageScore()))
                    .toList();

            results.add(new SearchResponse.RankedSiteResult(
                    i + 1,
                    root.title(),
                    root.url(),
                    tree.getTotalScore(),
                    root.pageScore(),
                    subpages.size(),
                    root.snippet(),
                    root.matches(),
                    subpages
            ));
        }

        return new SearchResponse(query, provider.providerName(), derived, results, null);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
