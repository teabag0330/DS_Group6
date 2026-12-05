package com.example.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Externalized configuration properties for search, scraping, scoring, and derivation.
 */
@ConfigurationProperties(prefix = "app.search")
public record SearchProperties(
        int maxResults,
        int topK,
        int countCap,
        int subpageMaxCount,
        int connectTimeoutMs,
        int readTimeoutMs,
        int derivedLimit,
        double userQueryWeight
) {
    public SearchProperties {
        if (maxResults <= 0) maxResults = 10;
        if (topK <= 0) topK = 10;
        if (countCap <= 0) countCap = 10;
        if (subpageMaxCount < 0) subpageMaxCount = 3;
        if (connectTimeoutMs <= 0) connectTimeoutMs = 3000;
        if (readTimeoutMs <= 0) readTimeoutMs = 5000;
        if (derivedLimit <= 0) derivedLimit = 6;
        if (userQueryWeight <= 0) userQueryWeight = 8.0;
    }
}
