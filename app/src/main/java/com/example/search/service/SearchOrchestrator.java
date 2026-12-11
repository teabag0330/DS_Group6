package com.example.search.service;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.QueryPreprocessResult;
import com.example.search.model.SearchCandidate;
import com.example.search.model.SearchResponse;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.provider.SearchProvider;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Main orchestrator:
 * Phase 1 (Language detection + Gemini Flash-Lite + LCS + timeout fallback)
 * -> Phase 2/3 (Direct 3C search or Progressive Degradation: 手機 -> 3C -> 科技 -> 非科技, with 3-layer WebTree scoring)
 * -> Phase 4 (MaxHeap Top-K + derived keywords + DebugTrace).
 */
@Service
public class SearchOrchestrator {
    private final List<SearchProvider> providers;
    private final GeminiQueryService geminiQueryService;
    private final KeywordCatalog keywordCatalog;
    private final SiteScoringService siteScoringService;
    private final RankingService rankingService;
    private final KeywordDeriver keywordDeriver;
    private final SearchProperties properties;
    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    public SearchOrchestrator(
            List<SearchProvider> providers,
            GeminiQueryService geminiQueryService,
            KeywordCatalog keywordCatalog,
            SiteScoringService siteScoringService,
            RankingService rankingService,
            KeywordDeriver keywordDeriver,
            SearchProperties properties
    ) {
        this.providers = providers;
        this.geminiQueryService = geminiQueryService;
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
        long t0 = System.nanoTime();
        SearchProvider provider = resolveActiveProvider();
        int topK = requestedTopK == null
                ? properties.topK()
                : Math.max(1, Math.min(requestedTopK, 20));

        // Phase 1: Language detection, Gemini Flash-Lite segmentation & 3C classification
        QueryPreprocessResult aiResult = geminiQueryService.preprocess(query);
        long t1 = System.nanoTime();

        List<String> queryTerms = aiResult.termStrings();
        List<KeywordDefinition> keywords = keywordCatalog.buildKeywordsForQuery(
                queryTerms,
                aiResult.detectedLanguage(),
                !aiResult.overallIs3c()
        );
        Set<String> queryTermSet = new LinkedHashSet<>(queryTerms);

        // Phase 2 & 3: Direct 3C search OR Progressive Degradation (手機 -> 3C -> 科技 -> 非科技)
        List<TierQuery> tierPlan = buildTierPlan(aiResult);
        Map<String, WebTree> treesByUrl = new LinkedHashMap<>();
        List<SearchResponse.CandidateSnapshot> allCandidateSnapshots = new ArrayList<>();
        List<SearchResponse.DegradationStep> degradationSteps = new ArrayList<>();

        long searchNanos = 0L;
        long scoringNanos = 0L;
        String finalUsedQuery = aiResult.effectiveQuery();
        int rankCounter = 0;

        for (TierQuery tier : tierPlan) {
            long sStart = System.nanoTime();
            List<SearchCandidate> raw = provider.search(tier.query(), properties.maxResults());
            searchNanos += (System.nanoTime() - sStart);

            List<SearchCandidate> newCandidates = new ArrayList<>();
            for (SearchCandidate c : raw) {
                String norm = normalizeUrl(c.url());
                if (norm.isEmpty() || treesByUrl.containsKey(norm)) {
                    continue;
                }
                rankCounter++;
                int rank = rankCounter;
                SearchCandidate sc = new SearchCandidate(c.title(), c.url(), c.snippet(), rank, c.publishedDate());
                newCandidates.add(sc);
                allCandidateSnapshots.add(new SearchResponse.CandidateSnapshot(
                        rank, tier.tierName(), c.title(), c.url(), c.publishedDate()
                ));
            }

            long pStart = System.nanoTime();
            if (!newCandidates.isEmpty()) {
                List<CompletableFuture<ScoredCandidate>> futures = new ArrayList<>(newCandidates.size());
                for (SearchCandidate candidate : newCandidates) {
                    futures.add(CompletableFuture.supplyAsync(() -> {
                        WebTree tree = siteScoringService.buildAndScoreSite(candidate, keywords, queryTermSet);
                        tree.setSourceTier(tier.tierName());
                        return new ScoredCandidate(normalizeUrl(candidate.url()), tree);
                    }, executor));
                }
                for (CompletableFuture<ScoredCandidate> f : futures) {
                    ScoredCandidate sc = f.join();
                    treesByUrl.putIfAbsent(sc.urlKey(), sc.tree());
                }
            }
            scoringNanos += (System.nanoTime() - pStart);

            int cumulative3cHits = count3cHits(treesByUrl.values());
            boolean enough3c = cumulative3cHits >= properties.min3cResults();
            boolean isMockSinglePass = "mock".equals(provider.providerName());
            boolean shouldStop = aiResult.overallIs3c() || enough3c || isMockSinglePass;

            degradationSteps.add(new SearchResponse.DegradationStep(
                    tier.tierName(),
                    tier.query(),
                    raw.size(),
                    newCandidates.size(),
                    cumulative3cHits,
                    shouldStop
            ));
            finalUsedQuery = tier.query();

            if (shouldStop) {
                break;
            }
        }

        // Phase 4: MaxHeap Top-K ranking + derived keywords
        long rStart = System.nanoTime();
        List<WebTree> rankedTrees = rankingService.rank(new ArrayList<>(treesByUrl.values()), topK);
        List<String> derived = keywordDeriver.derive(rankedTrees, aiResult.rawQuery());
        long rEnd = System.nanoTime();

        List<SearchResponse.RankedSiteResult> results = buildResultDtos(rankedTrees);

        SearchResponse.AiPreprocessSummary aiSummary = new SearchResponse.AiPreprocessSummary(
                aiResult.detectedLanguage().label(),
                aiResult.rawQuery(),
                finalUsedQuery,
                aiResult.terms(),
                aiResult.overallIs3c(),
                aiResult.addedImplicitTopic(),
                aiResult.implicitTopicTerm(),
                aiResult.lcsScore(),
                aiResult.retryCount(),
                aiResult.elapsedMs(),
                aiResult.status(),
                aiResult.model(),
                aiResult.errorDetail()
        );

        SearchResponse.ScoringConfigSnapshot configSnapshot = new SearchResponse.ScoringConfigSnapshot(
                properties.countCap(),
                properties.titleCountCap(),
                properties.titleMultiplier(),
                properties.queryToDefaultRatio(),
                properties.maxKeywordScore(),
                properties.maxInputScore(),
                properties.subpageMaxDepth(),
                properties.subpageFanOut(),
                properties.maxPagesPerSite(),
                properties.depthDecay(),
                properties.min3cResults(),
                properties.min3cScore()
        );

        SearchResponse.DebugTrace debugTrace = new SearchResponse.DebugTrace(
                toMs(rEnd - t0),
                toMs(t1 - t0),
                toMs(searchNanos),
                toMs(scoringNanos),
                toMs(rEnd - rStart),
                allCandidateSnapshots.size(),
                keywords.size(),
                List.copyOf(queryTermSet),
                degradationSteps,
                configSnapshot,
                allCandidateSnapshots
        );

        return new SearchResponse(aiResult.rawQuery(), provider.providerName(), derived, results, null, aiSummary, debugTrace);
    }

    private List<TierQuery> buildTierPlan(QueryPreprocessResult aiResult) {
        String joined = String.join(" ", aiResult.termStrings()).trim();
        if (joined.isEmpty()) {
            joined = aiResult.rawQuery();
        }
        if (aiResult.overallIs3c()) {
            return List.of(new TierQuery("DIRECT_3C", joined));
        }

        // For non-3C queries, use Gemini's homonym focusTerm (e.g. "馬里亞納" in "馬里亞納海溝") if provided;
        // otherwise keep the full query so unrelated queries (e.g. "台北牛肉麵推薦") degrade cleanly to Tier 4.
        String target = (aiResult.focusTerm() != null && !aiResult.focusTerm().isBlank())
                ? aiResult.focusTerm()
                : joined;

        List<String> prefixes = keywordCatalog.getDegradationPrefixes(aiResult.detectedLanguage());
        List<TierQuery> plan = new ArrayList<>(4);
        for (String prefix : prefixes) {
            plan.add(new TierQuery(prefix, prefix + " " + target));
        }
        plan.add(new TierQuery("非科技", aiResult.rawQuery()));
        return plan;
    }

    private int count3cHits(Iterable<WebTree> trees) {
        int hits = 0;
        for (WebTree t : trees) {
            WebPageResult root = t.getRoot().getPage();
            if (root.hardware3cScore() >= properties.min3cScore() && root.hardware3cDistinctCount() >= 3) {
                hits++;
            }
        }
        return hits;
    }

    private static List<SearchResponse.RankedSiteResult> buildResultDtos(List<WebTree> rankedTrees) {
        List<SearchResponse.RankedSiteResult> results = new ArrayList<>(rankedTrees.size());
        for (int i = 0; i < rankedTrees.size(); i++) {
            WebTree tree = rankedTrees.get(i);
            WebPageResult root = tree.getRoot().getPage();
            List<WebNode> subnodes = tree.getAllSubpageNodes();
            List<SearchResponse.SubpageSummary> subpages = subnodes.stream()
                    .map(n -> new SearchResponse.SubpageSummary(
                            n.getDepth(),
                            n.getPage().title(),
                            n.getPage().url(),
                            n.getPage().pageScore(),
                            n.getDecayedContribution(),
                            n.getPage().fetched(),
                            n.getPage().fetchError()
                    ))
                    .toList();

            WebTree.ScoreBreakdown bd = tree.getScoreBreakdown();
            SearchResponse.ScoreBreakdownSummary breakdownSummary = bd == null ? null : new SearchResponse.ScoreBreakdownSummary(
                    bd.treeScore(),
                    bd.default3cScore(),
                    bd.finalScore(),
                    bd.queryCapTriggered(),
                    bd.scoreCapTriggered(),
                    bd.sourceTier(),
                    bd.publishedDate()
            );

            results.add(new SearchResponse.RankedSiteResult(
                    i + 1,
                    tree.getSearchRank(),
                    root.title(),
                    root.url(),
                    tree.getFinalScore(),
                    tree.getTotalScore(),
                    root.pageScore(),
                    root.titleScore(),
                    subpages.size(),
                    root.fetched(),
                    root.fetchError(),
                    tree.getPublishedDate(),
                    root.snippet(),
                    breakdownSummary,
                    root.matches(),
                    subpages
            ));
        }
        return results;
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

    private static long toMs(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, nanos));
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    private record TierQuery(String tierName, String query) {}
    private record ScoredCandidate(String urlKey, WebTree tree) {}
}
