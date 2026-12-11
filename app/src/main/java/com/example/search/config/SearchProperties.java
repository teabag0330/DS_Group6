package com.example.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.List;

/**
 * Externalized configuration properties for Phase 1 AI preprocessing,
 * Phase 2 progressive degradation, and Phase 3 3-layer WebTree scoring.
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
        double userQueryWeight,
        long aiTimeoutMs,
        int aiMaxRetries,
        double lcsThreshold,
        int min3cResults,
        double min3cScore,
        int subpageMaxDepth,
        List<Integer> subpageFanOut,
        int maxPagesPerSite,
        double depthDecay,
        double titleMultiplier,
        int titleCountCap,
        int queryToDefaultRatio,
        double maxKeywordScore,
        double maxInputScore
) {
    @ConstructorBinding
    public SearchProperties {
        if (maxResults <= 0) maxResults = 10;
        if (topK <= 0) topK = 10;
        if (countCap <= 0) countCap = 10;
        if (subpageMaxCount < 0) subpageMaxCount = 3;
        if (connectTimeoutMs <= 0) connectTimeoutMs = 3000;
        if (readTimeoutMs <= 0) readTimeoutMs = 5000;
        if (derivedLimit <= 0) derivedLimit = 6;
        if (userQueryWeight <= 0) userQueryWeight = 8.0;
        if (aiTimeoutMs <= 0) aiTimeoutMs = 8000;
        if (aiMaxRetries < 0) aiMaxRetries = 2;
        if (lcsThreshold <= 0 || lcsThreshold > 1.0) lcsThreshold = 2.0 / 3.0;
        if (min3cResults <= 0) min3cResults = 3;
        if (min3cScore <= 0) min3cScore = 5.0;
        if (subpageMaxDepth < 0) subpageMaxDepth = 3;
        if (subpageFanOut == null || subpageFanOut.isEmpty()) subpageFanOut = List.of(3, 2, 1);
        if (maxPagesPerSite <= 0) maxPagesPerSite = 12;
        if (depthDecay <= 0 || depthDecay > 1.0) depthDecay = 0.5;
        if (titleMultiplier <= 0) titleMultiplier = 3.0;
        if (titleCountCap <= 0) titleCountCap = 2;
        if (queryToDefaultRatio <= 0) queryToDefaultRatio = 5;
        if (maxKeywordScore <= 0) maxKeywordScore = 50.0;
        if (maxInputScore <= 0) maxInputScore = 60.0;
    }

    /** Convenience constructor preserving compatibility with existing unit tests. */
    public SearchProperties(
            int maxResults,
            int topK,
            int countCap,
            int subpageMaxCount,
            int connectTimeoutMs,
            int readTimeoutMs,
            int derivedLimit,
            double userQueryWeight
    ) {
        this(
                maxResults, topK, countCap, subpageMaxCount,
                connectTimeoutMs, readTimeoutMs, derivedLimit, userQueryWeight,
                8000, 2, 2.0 / 3.0, 3, 5.0,
                3, List.of(subpageMaxCount > 0 ? subpageMaxCount : 3, 2, 1), 12, 0.5,
                3.0, 2, 5, 50.0, 60.0
        );
    }

    public int fanOutAtDepth(int depth) {
        if (depth < 0 || depth >= subpageMaxDepth) {
            return 0;
        }
        if (depth < subpageFanOut.size()) {
            return Math.max(0, subpageFanOut.get(depth));
        }
        return Math.max(0, subpageFanOut.get(subpageFanOut.size() - 1));
    }
}
