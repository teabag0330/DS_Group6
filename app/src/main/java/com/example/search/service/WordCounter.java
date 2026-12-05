package com.example.search.service;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordMatch;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-text keyword counter using built-in Java collections, optional ASCII word-boundary checks,
 * and per-keyword countCap normalization (Plan B).
 */
@Service
public class WordCounter {
    private final int countCap;

    public WordCounter(SearchProperties properties) {
        this.countCap = properties.countCap();
    }

    public List<KeywordMatch> countMatches(String plainText, List<KeywordDefinition> keywords) {
        if (plainText == null || plainText.isBlank() || keywords == null || keywords.isEmpty()) {
            return List.of();
        }
        String lowerText = plainText.toLowerCase(Locale.ROOT);
        List<KeywordMatch> matches = new ArrayList<>();

        for (KeywordDefinition def : keywords) {
            int rawCount = countOccurrences(plainText, lowerText, def);
            if (rawCount > 0) {
                int effective = Math.min(rawCount, countCap);
                double score = effective * def.weight();
                matches.add(new KeywordMatch(def.name(), rawCount, effective, def.weight(), score));
            }
        }

        // Sort highest absolute impact first for clean UI display
        matches.sort(Comparator
                .comparingDouble((KeywordMatch m) -> Math.abs(m.score())).reversed()
                .thenComparing(Comparator.comparingInt(KeywordMatch::count).reversed()));
        return matches;
    }

    private int countOccurrences(String plainText, String lowerText, KeywordDefinition def) {
        String target = def.name();
        if (target == null || target.isBlank()) {
            return 0;
        }
        if (def.wordBoundary()) {
            Pattern pattern = Pattern.compile("(?i)(?<![A-Za-z])" + Pattern.quote(target) + "(?![A-Za-z])");
            Matcher matcher = pattern.matcher(plainText);
            int count = 0;
            while (matcher.find()) {
                count++;
            }
            return count;
        }
        String lowerKey = target.toLowerCase(Locale.ROOT);
        int count = 0;
        int idx = 0;
        while ((idx = lowerText.indexOf(lowerKey, idx)) != -1) {
            count++;
            idx += lowerKey.length();
        }
        return count;
    }
}
