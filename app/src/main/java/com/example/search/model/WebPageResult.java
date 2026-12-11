package com.example.search.model;

import java.util.List;

/**
 * Pure data model holding a single page's cleaned text and keyword scoring results.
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
        double titleScore,
        double hardware3cScore,
        int hardware3cDistinctCount,
        int negativeDistinctCount,
        double marketingDiscount,
        boolean queryCapTriggered,
        boolean positiveCapTriggered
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
                0, true, null, 0.0, 0.0, 0, 0, 1.0, false, false);
    }
}
