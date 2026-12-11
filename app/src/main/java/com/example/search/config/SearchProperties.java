package com.example.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.List;

/**
 * Externalized configuration properties for Phase 1 AI preprocessing,
 * Phase 2 progressive degradation, and Phase 3 WebTree scoring & anti-marketing cap.
 */
@ConfigurationProperties(prefix = "app.search")
public record SearchProperties(
        int maxResults,
        int topK,
        int countCap,
        int titleCountCap,
        double titleMultiplier,
        double userQueryWeight,
        double maxKeywordScore,
        double maxPositiveScore,
        double marketingDiscountStep,
        int queryToDefaultRatio,
        int topicToQueryRatio,
        int topicMinCount,
        int connectTimeoutMs,
        int readTimeoutMs,
        int derivedLimit,
        long aiTimeoutMs,
        int aiMaxRetries,
        double lcsThreshold,
        int min3cResults,
        double min3cScore,
        int subpageMaxDepth,
        List<Integer> subpageFanOut,
        int maxPagesPerSite,
        double depthDecay
) {
    @ConstructorBinding
    public SearchProperties {
        if (maxResults <= 0) maxResults = 10;
        if (topK <= 0) topK = 10;
        if (countCap <= 0) countCap = 10;
        if (titleCountCap <= 0) titleCountCap = 2;
        if (titleMultiplier <= 0) titleMultiplier = 3.0;
        if (userQueryWeight <= 0) userQueryWeight = 8.0;
        if (maxKeywordScore <= 0) maxKeywordScore = 50.0;
        if (maxPositiveScore <= 0) maxPositiveScore = 250.0;
        if (marketingDiscountStep < 0 || marketingDiscountStep > 0.5) marketingDiscountStep = 0.15;
        if (queryToDefaultRatio <= 0) queryToDefaultRatio = 5;
        if (topicToQueryRatio <= 0) topicToQueryRatio = 5;
        if (topicMinCount <= 0) topicMinCount = 5;
        if (connectTimeoutMs <= 0) connectTimeoutMs = 3000;
        if (readTimeoutMs <= 0) readTimeoutMs = 5000;
        if (derivedLimit <= 0) derivedLimit = 6;
        if (aiTimeoutMs <= 0) aiTimeoutMs = 8000;
        if (aiMaxRetries < 0) aiMaxRetries = 2;
        if (lcsThreshold <= 0 || lcsThreshold > 1.0) lcsThreshold = 2.0 / 3.0;
        if (min3cResults <= 0) min3cResults = 3;
        if (min3cScore <= 0) min3cScore = 15.0;
        if (subpageMaxDepth < 0) subpageMaxDepth = 3;
        if (subpageFanOut == null || subpageFanOut.isEmpty()) subpageFanOut = List.of(2, 1, 1);
        if (maxPagesPerSite <= 0) maxPagesPerSite = 6;
        if (depthDecay <= 0 || depthDecay > 1.0) depthDecay = 0.4;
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
                maxResults, topK, countCap, 2, 3.0, userQueryWeight,
                50.0, 250.0, 0.15, 5, 5, 5,
                connectTimeoutMs, readTimeoutMs, derivedLimit,
                8000, 2, 2.0 / 3.0, 3, 15.0,
                3, List.of(subpageMaxCount > 0 ? subpageMaxCount : 2, 1, 1), 12, 0.5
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
