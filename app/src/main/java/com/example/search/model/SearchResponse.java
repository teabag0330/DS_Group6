package com.example.search.model;

import java.util.List;

/**
 * API JSON response contract returned by /api/search, including Phase 1 AI diagnostics,
 * Phase 2 progressive degradation trace (手機 -> 3C -> 科技 -> 非科技),
 * 3-layer subpage details, and Phase 3/4 scoring breakdown.
 */
public record SearchResponse(
        String query,
        String provider,
        List<String> derivedKeywords,
        List<RankedSiteResult> results,
        String error,
        AiPreprocessSummary aiPreprocess,
        DebugTrace debugTrace
) {
    public SearchResponse(
            String query,
            String provider,
            List<String> derivedKeywords,
            List<RankedSiteResult> results,
            String error
    ) {
        this(query, provider, derivedKeywords, results, error, null, null);
    }

    public record AiPreprocessSummary(
            String detectedLanguage,
            String rawQuery,
            String effectiveQuery,
            List<QueryPreprocessResult.TermClassification> terms,
            boolean overallIs3c,
            boolean addedImplicitTopic,
            String implicitTopicTerm,
            double lcsScore,
            int retryCount,
            long elapsedMs,
            String status,
            String model,
            String errorDetail
    ) {}

    public record DegradationStep(
            String tier,
            String querySent,
            int fetchedCount,
            int newSitesScored,
            int cumulative3cHits,
            boolean stoppedHere
    ) {}

    public record DebugTrace(
            long totalElapsedMs,
            long aiElapsedMs,
            long searchElapsedMs,
            long scoringElapsedMs,
            long rankingElapsedMs,
            int candidateCount,
            int keywordCatalogCount,
            List<String> queryTermsUsed,
            List<DegradationStep> degradationSteps,
            ScoringConfigSnapshot scoringConfig,
            List<CandidateSnapshot> rawCandidates
    ) {}

    public record ScoringConfigSnapshot(
            int countCap,
            int titleCountCap,
            double titleMultiplier,
            int queryToDefaultRatio,
            double maxKeywordScore,
            double maxInputScore,
            int subpageMaxDepth,
            List<Integer> subpageFanOut,
            int maxPagesPerSite,
            double depthDecay,
            int min3cResults,
            double min3cScore
    ) {}

    public record CandidateSnapshot(
            int searchRank,
            String sourceTier,
            String title,
            String url,
            String publishedDate
    ) {}

    public record SubpageSummary(
            int depth,
            String title,
            String url,
            double score,
            double decayedScore,
            boolean fetched,
            String fetchError
    ) {}

    public record ScoreBreakdownSummary(
            double treeScore,
            double default3cScore,
            double finalScore,
            boolean queryCapTriggered,
            boolean scoreCapTriggered,
            String sourceTier,
            String publishedDate
    ) {}

    public record RankedSiteResult(
            int rank,
            int searchRank,
            String title,
            String url,
            double score,
            double treeScore,
            double pageScore,
            double titleScore,
            int subpageCount,
            boolean fetched,
            String fetchError,
            String publishedDate,
            String snippet,
            ScoreBreakdownSummary scoreBreakdown,
            List<KeywordMatch> keywords,
            List<SubpageSummary> subpages
    ) {}
}
