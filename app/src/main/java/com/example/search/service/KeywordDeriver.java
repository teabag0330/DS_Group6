package com.example.search.service;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.SearchProperties;
import com.example.search.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 4: Derives frequent related 3C keywords from Top-K site trees,
 * filtering out externalized stopwords and original query terms.
 */
@Service
public class KeywordDeriver {
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9\\-]{1,20}|[\\u4e00-\\u9fff]{2,6}");

    private final KeywordCatalog catalog;
    private final SearchProperties properties;

    public KeywordDeriver(KeywordCatalog catalog, SearchProperties properties) {
        this.catalog = catalog;
        this.properties = properties;
    }

    public List<String> derive(List<WebTree> topTrees, String originalQuery) {
        if (topTrees == null || topTrees.isEmpty()) {
            return List.of();
        }

        Set<String> stopwords = catalog.getStopwords();
        Set<String> queryTokens = new HashSet<>();
        if (originalQuery != null) {
            for (String token : originalQuery.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
                if (!token.isBlank()) queryTokens.add(token);
            }
        }

        Map<String, Integer> freq = new HashMap<>();
        Map<String, String> display = new HashMap<>();
        int sampleLimit = Math.min(3, topTrees.size());

        for (int i = 0; i < sampleLimit; i++) {
            WebTree tree = topTrees.get(i);
            if (tree.getTotalScore() <= 0) continue;
            Matcher m = TOKEN_PATTERN.matcher(tree.collectAllPlainText());
            while (m.find()) {
                String token = m.group();
                String lower = token.toLowerCase(Locale.ROOT);
                if (stopwords.contains(lower) || queryTokens.contains(lower)) {
                    continue;
                }
                freq.merge(lower, 1, Integer::sum);
                display.putIfAbsent(lower, token);
            }
        }

        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(freq.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        int limit = properties.derivedLimit();
        Set<String> seenLower = new LinkedHashSet<>();
        List<String> result = new ArrayList<>(limit);

        // 1. Prioritize cross-site title LCS suggestions (from BeatGoogle's LcsSuggester)
        for (String term : LcsSuggester.suggest(originalQuery, topTrees, limit)) {
            String lower = term.toLowerCase(Locale.ROOT);
            if (!stopwords.contains(lower) && seenLower.add(lower)) {
                result.add(term);
                if (result.size() >= limit) {
                    return result;
                }
            }
        }

        // 2. Supplement with frequent body terms from top-ranked site trees
        for (Map.Entry<String, Integer> entry : sorted) {
            if (result.size() >= limit) {
                break;
            }
            if (seenLower.add(entry.getKey())) {
                result.add(display.get(entry.getKey()));
            }
        }
        return result;
    }
}
