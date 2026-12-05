package com.example.search.model;

import java.util.List;

/**
 * API JSON response contract returned by /api/search.
 */
public record SearchResponse(
        String query,
        String provider,
        List<String> derivedKeywords,
        List<RankedSiteResult> results,
        String error
) {
    public record SubpageSummary(
            String title,
            String url,
            double score
    ) {}

    public record RankedSiteResult(
            int rank,
            String title,
            String url,
            double score,
            double pageScore,
            int subpageCount,
            String snippet,
            List<KeywordMatch> keywords,
            List<SubpageSummary> subpages
    ) {}
}
