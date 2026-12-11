package com.example.search.model;

import java.util.List;

/**
 * Simplified API JSON response contract returned by /api/search,
 * including Phase 1 AI status, Phase 2 degradation steps, 3-layer subpages, and score breakdown.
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
            List<CandidateSnapshot> rawCandidates
    ) {}

    public record CandidateSnapshot(
            int searchRank,
            String sourceTier,
            String title,
            String url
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
            double hardware3cScore,
            double marketingDiscount,
            int negativeDistinctCount,
            boolean queryCapTriggered,
            boolean positiveCapTriggered,
            String sourceTier
    ) {}

    public record RankedSiteResult(
            int rank,
            int searchRank,
            String title,
            String url,
            double score,
            double pageScore,
            double titleScore,
            int subpageCount,
            boolean fetched,
            String fetchError,
            String snippet,
            ScoreBreakdownSummary scoreBreakdown,
            List<KeywordMatch> keywords,
            List<SubpageSummary> subpages
    ) {}
}
