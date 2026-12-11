package com.example.search.model;

import java.util.List;
import java.util.Set;

/**
 * Pure data model holding a single page's cleaned text and keyword scoring results (zero I/O).
 */
public record WebPageResult(
        String url,
        String title,
        String snippet,
        String plainText,
        List<KeywordMatch> matches,
        double pageScore,
        int depth,
        boolean fetched,
        String fetchError,
        String publishedDate,
        double titleScore,
        double default3cScore,
        int default3cDistinctCount,
        double hardware3cScore,
        int hardware3cDistinctCount,
        int positiveCount,
        int negativeCount,
        boolean queryCapTriggered,
        boolean scoreCapTriggered,
        Set<String> matchedQueryTerms
) {
    public WebPageResult(
            String url,
            String title,
            String snippet,
            String plainText,
            List<KeywordMatch> matches,
            double pageScore
    ) {
        this(url, title, snippet, plainText, matches, pageScore,
                0, true, null, null, 0.0, 0.0, 0, 0.0, 0, 0, 0, false, false, Set.of());
    }
}
