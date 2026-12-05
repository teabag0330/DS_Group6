package com.example.search.service;

import java.util.List;

/**
 * Abstracts HTML fetching, plain-text extraction, and same-domain sub-link discovery.
 */
public interface PageFetcher {

    record FetchedPage(
            String title,
            String plainText,
            List<String> sameDomainChildUrls
    ) {}

    FetchedPage fetch(String url, String fallbackTitle, String fallbackSnippet, int maxChildLinks);
}
