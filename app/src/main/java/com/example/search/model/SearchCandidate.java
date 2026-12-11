package com.example.search.model;

/**
 * Candidate search result returned by a {@link com.example.search.provider.SearchProvider}.
 */
public record SearchCandidate(
        String title,
        String url,
        String snippet,
        int searchRank,
        String publishedDate
) {
    public SearchCandidate(String title, String url, String snippet) {
        this(title, url, snippet, 0, null);
    }
}
