package com.example.search.model;

/**
 * Per-page keyword match result including raw count and capped effective count.
 */
public record KeywordMatch(
        String name,
        int count,
        int effectiveCount,
        double weight,
        double score
) {}
