package com.example.search.model;

/**
 * Per-page keyword match result including raw count, 5:1/countCap effective count, and title hits.
 */
public record KeywordMatch(
        String name,
        int count,
        int effectiveCount,
        int titleCount,
        double weight,
        double score
) {
    public KeywordMatch(String name, int count, int effectiveCount, double weight, double score) {
        this(name, count, effectiveCount, 0, weight, score);
    }
}
