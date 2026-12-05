package com.example.search.model;

import java.util.List;

/**
 * Pure data model holding a single page's cleaned text and keyword scoring results (zero I/O).
 */
public record WebPageResult(
        String url,
        String title,
        String snippet,
        String plainText,
        List<KeywordMatch> matches,
        double pageScore
) {}
