package com.example.search.model;

import com.example.search.config.QueryLanguage;

import java.util.List;

/**
 * Result of Phase 1 query preprocessing (language detection, Gemini Flash-Lite segmentation/3C check,
 * optional 3C homonym focusTerm, LCS validation, and timeout/fallback status).
 */
public record QueryPreprocessResult(
        String rawQuery,
        String effectiveQuery,
        QueryLanguage detectedLanguage,
        List<TermClassification> terms,
        boolean overallIs3c,
        String focusTerm,
        boolean addedImplicitTopic,
        String implicitTopicTerm,
        double lcsScore,
        int retryCount,
        long elapsedMs,
        String status,
        String model,
        String errorDetail
) {
    public QueryPreprocessResult(
            String rawQuery,
            String effectiveQuery,
            QueryLanguage detectedLanguage,
            List<TermClassification> terms,
            boolean overallIs3c,
            boolean addedImplicitTopic,
            String implicitTopicTerm,
            double lcsScore,
            int retryCount,
            long elapsedMs,
            String status,
            String model,
            String errorDetail
    ) {
        this(rawQuery, effectiveQuery, detectedLanguage, terms, overallIs3c, null,
                addedImplicitTopic, implicitTopicTerm, lcsScore, retryCount, elapsedMs, status, model, errorDetail);
    }

    public record TermClassification(
            String text,
            boolean is3c
    ) {}

    public List<String> termStrings() {
        return terms == null ? List.of() : terms.stream().map(TermClassification::text).toList();
    }
}
