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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Main orchestrator:
 * Phase 1 (Language detection + Gemini Flash-Lite + LCS + timeout fallback)
 * -> Phase 2/3 (Direct 3C or Fast 2-Stage Degradation: Stage 1 手機 -> Stage 2 parallel 3C/科技/非科技, with 3-layer WebTree scoring)
 * -> Phase 4 (MaxHeap Top-K + derived keywords + DebugTrace).
 */
@Service
public class SearchOrchestrator {
    private static final int STAGE2_3C_CAP = 2;
    private static final int STAGE2_TECH_CAP = 2;
    private static final int STAGE2_MAX_TOTAL_SITES = 10;

    private final List<SearchProvider> providers;
    private final GeminiQueryService geminiQueryService;
    private final KeywordCatalog keywordCatalog;
    private final SiteScoringService siteScoringService;
    private final RankingService rankingService;
    private final KeywordDeriver keywordDeriver;
    private final SearchProperties properties;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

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

        // Phase 1: Language detection & Gemini Flash-Lite preprocessing
        QueryPreprocessResult aiResult = geminiQueryService.preprocess(query);
        long t1 = System.nanoTime();

        List<String> queryTerms = aiResult.termStrings();
        List<KeywordDefinition> keywords = keywordCatalog.buildKeywordsForQuery(
                queryTerms,
                aiResult.detectedLanguage(),
                !aiResult.overallIs3c()
        );
        Set<String> queryTermSet = new LinkedHashSet<>(queryTerms);
        Set<String> topicCapTerms = keywordCatalog.getTopicCapTerms();

        // Phase 2 & 3: Direct 3C search OR Fast 2-Stage Degradation (Stage 1 手機 -> Stage 2 parallel 3C/科技/非科技)
        List<TierQuery> tierPlan = buildTierPlan(aiResult);
        Map<String, WebTree> treesByUrl = new LinkedHashMap<>();
        Set<String> blockedHosts = ConcurrentHashMap.newKeySet();
        List<SearchResponse.CandidateSnapshot> allCandidateSnapshots = new ArrayList<>();
        List<SearchResponse.DegradationStep> degradationSteps = new ArrayList<>();

        long searchNanos = 0L;
        long scoringNanos = 0L;
        String finalUsedQuery = aiResult.effectiveQuery();
        int rankCounter = 0;

        boolean isMockSinglePass = "mock".equals(provider.providerName());
        TierQuery stage1Tier = tierPlan.get(0);

        // Stage 1: DIRECT_3C (if overall 3C) OR Tier 1 (手機 / 手机 / cellphone)
        long s1SearchStart = System.nanoTime();
        List<SearchCandidate> stage1Raw = provider.search(stage1Tier.query(), properties.maxResults());
        searchNanos += (System.nanoTime() - s1SearchStart);

        List<SearchCandidate> stage1Candidates = new ArrayList<>();
        for (SearchCandidate c : stage1Raw) {
            String norm = normalizeUrl(c.url());
            if (norm.isEmpty() || treesByUrl.containsKey(norm)) {
                continue;
            }
            rankCounter++;
            SearchCandidate sc = new SearchCandidate(c.title(), c.url(), c.snippet(), rankCounter);
            stage1Candidates.add(sc);
            treesByUrl.put(norm, null);
            allCandidateSnapshots.add(new SearchResponse.CandidateSnapshot(
                    rankCounter, stage1Tier.tierName(), c.title(), c.url()
            ));
        }

        long s1ScoreStart = System.nanoTime();
        scoreCandidateBatch(stage1Candidates, stage1Tier.tierName(), keywords, queryTermSet, topicCapTerms, blockedHosts, treesByUrl);
        scoringNanos += (System.nanoTime() - s1ScoreStart);

        int cumulative3cHits = count3cHits(treesByUrl.values());
        boolean stoppedAtStage1 = aiResult.overallIs3c()
                || cumulative3cHits >= properties.min3cResults()
                || isMockSinglePass
                || tierPlan.size() <= 1;

        degradationSteps.add(new SearchResponse.DegradationStep(
                stage1Tier.tierName(),
                stage1Tier.query(),
                stage1Raw.size(),
                stage1Candidates.size(),
                cumulative3cHits,
                stoppedAtStage1
        ));
        finalUsedQuery = stage1Tier.query();

        // Stage 2: When Stage 1 does not reach min3cResults, execute remaining Tavily queries in parallel,
        // allocate balanced candidate slots (preserving 非科技 relevance), and score in one parallel batch.
        if (!stoppedAtStage1) {
            List<TierQuery> remainingTiers = tierPlan.subList(1, tierPlan.size());
            long s2SearchStart = System.nanoTime();
            List<CompletableFuture<List<SearchCandidate>>> searchFutures = remainingTiers.stream()
                    .map(t -> CompletableFuture.supplyAsync(() -> provider.search(t.query(), properties.maxResults()), executor))
                    .toList();
            List<List<SearchCandidate>> stage2RawResults = searchFutures.stream()
                    .map(CompletableFuture::join)
                    .toList();
            searchNanos += (System.nanoTime() - s2SearchStart);

            List<TaggedCandidate> stage2Batch = new ArrayList<>();
            Map<String, Integer> addedPerTier = new LinkedHashMap<>();

            for (int tIdx = 0; tIdx < remainingTiers.size(); tIdx++) {
                TierQuery tier = remainingTiers.get(tIdx);
                List<SearchCandidate> raw = stage2RawResults.get(tIdx);
                boolean isLastTier = (tIdx == remainingTiers.size() - 1);
                int tierCap = isLastTier
                        ? Math.max(4, STAGE2_MAX_TOTAL_SITES - stage2Batch.size())
                        : (tIdx == 0 ? STAGE2_3C_CAP : STAGE2_TECH_CAP);

                int added = 0;
                for (SearchCandidate c : raw) {
                    if (added >= tierCap || stage2Batch.size() >= STAGE2_MAX_TOTAL_SITES) {
                        break;
                    }
                    String norm = normalizeUrl(c.url());
                    if (norm.isEmpty() || treesByUrl.containsKey(norm)) {
                        continue;
                    }
                    rankCounter++;
                    SearchCandidate sc = new SearchCandidate(c.title(), c.url(), c.snippet(), rankCounter);
                    treesByUrl.put(norm, null);
                    stage2Batch.add(new TaggedCandidate(tier.tierName(), sc));
                    allCandidateSnapshots.add(new SearchResponse.CandidateSnapshot(
                            rankCounter, tier.tierName(), c.title(), c.url()
                    ));
                    added++;
                }
                addedPerTier.put(tier.tierName(), added);
            }

            long s2ScoreStart = System.nanoTime();
            scoreTaggedBatch(stage2Batch, keywords, queryTermSet, topicCapTerms, blockedHosts, treesByUrl);
            scoringNanos += (System.nanoTime() - s2ScoreStart);

            int total3cHits = count3cHits(treesByUrl.values());
            for (int tIdx = 0; tIdx < remainingTiers.size(); tIdx++) {
                TierQuery tier = remainingTiers.get(tIdx);
                boolean isLast = (tIdx == remainingTiers.size() - 1);
                degradationSteps.add(new SearchResponse.DegradationStep(
                        tier.tierName(),
                        tier.query(),
                        stage2RawResults.get(tIdx).size(),
                        addedPerTier.getOrDefault(tier.tierName(), 0),
                        total3cHits,
                        isLast
                ));
            }
            String fallbackQuery = remainingTiers.get(remainingTiers.size() - 1).query();
            finalUsedQuery = stage1Tier.query() + " → " + fallbackQuery;
        }
        treesByUrl.values().removeIf(java.util.Objects::isNull);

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
                aiResult.lcsScore(),
                aiResult.retryCount(),
                aiResult.elapsedMs(),
                aiResult.status(),
                aiResult.model(),
                aiResult.errorDetail()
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

    private void scoreCandidateBatch(
            List<SearchCandidate> candidates,
            String tierName,
            List<KeywordDefinition> keywords,
            Set<String> queryTermSet,
            Set<String> topicCapTerms,
            Set<String> blockedHosts,
            Map<String, WebTree> treesByUrl
    ) {
        if (candidates.isEmpty()) return;
        List<TaggedCandidate> tagged = candidates.stream()
                .map(c -> new TaggedCandidate(tierName, c))
                .toList();
        scoreTaggedBatch(tagged, keywords, queryTermSet, topicCapTerms, blockedHosts, treesByUrl);
    }

    private void scoreTaggedBatch(
            List<TaggedCandidate> candidates,
            List<KeywordDefinition> keywords,
            Set<String> queryTermSet,
            Set<String> topicCapTerms,
            Set<String> blockedHosts,
            Map<String, WebTree> treesByUrl
    ) {
        if (candidates.isEmpty()) return;
        List<CompletableFuture<ScoredCandidate>> futures = new ArrayList<>(candidates.size());
        for (TaggedCandidate tc : candidates) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                WebTree tree = siteScoringService.buildAndScoreSite(
                        tc.candidate(), keywords, queryTermSet, topicCapTerms, blockedHosts
                );
                tree.setSourceTier(tc.tierName());
                return new ScoredCandidate(normalizeUrl(tc.candidate().url()), tree);
            }, executor));
        }
        for (CompletableFuture<ScoredCandidate> f : futures) {
            ScoredCandidate sc = f.join();
            treesByUrl.put(sc.urlKey(), sc.tree());
        }
    }

    private int count3cHits(Iterable<WebTree> trees) {
        int hits = 0;
        for (WebTree t : trees) {
            if (t == null) continue;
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
                    bd.hardware3cScore(),
                    bd.marketingDiscount(),
                    bd.negativeDistinctCount(),
                    bd.queryCapTriggered(),
                    bd.positiveCapTriggered(),
                    bd.sourceTier()
            );

            results.add(new SearchResponse.RankedSiteResult(
                    i + 1,
                    tree.getSearchRank(),
                    root.title(),
                    root.url(),
                    tree.getFinalScore(),
                    root.pageScore(),
                    root.titleScore(),
                    subpages.size(),
                    root.fetched(),
                    root.fetchError(),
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
    private record TaggedCandidate(String tierName, SearchCandidate candidate) {}
    private record ScoredCandidate(String urlKey, WebTree tree) {}
}
