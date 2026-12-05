package com.example.search.model;

/**
 * Immutable definition of a scoring keyword loaded from keywords.json.
 */
public record KeywordDefinition(
        String category,
        String name,
        double weight,
        boolean wordBoundary
) {}
