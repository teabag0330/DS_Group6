package com.example.search.provider;

import com.example.search.model.SearchCandidate;

import java.util.List;

/**
 * Abstraction for external or offline search engines.
 */
public interface SearchProvider {
    String providerName();
    boolean isAvailable();
    List<SearchCandidate> search(String query, int maxResults);
}
