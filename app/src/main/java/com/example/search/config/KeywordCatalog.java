package com.example.search.config;

import com.example.search.model.KeywordDefinition;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Loads externalized keywords.json and stopwords.txt at startup and builds per-query keyword lists.
 */
@Component
public class KeywordCatalog {
    private final List<KeywordDefinition> defaultKeywords;
    private final Set<String> stopwords;
    private final SearchProperties properties;

    public KeywordCatalog(ObjectMapper objectMapper, SearchProperties properties) throws IOException {
        this.properties = properties;
        this.defaultKeywords = loadKeywords(objectMapper);
        this.stopwords = loadStopwords();
    }

    private List<KeywordDefinition> loadKeywords(ObjectMapper objectMapper) throws IOException {
        ClassPathResource resource = new ClassPathResource("keywords.json");
        try (var is = resource.getInputStream()) {
            List<KeywordDefinition> loaded = objectMapper.readValue(is, new TypeReference<>() {});
            return Collections.unmodifiableList(loaded);
        }
    }

    private Set<String> loadStopwords() throws IOException {
        ClassPathResource resource = new ClassPathResource("stopwords.txt");
        Set<String> loaded = new HashSet<>();
        try (var reader = new BufferedReader(new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim().toLowerCase(Locale.ROOT);
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    loaded.add(trimmed);
                }
            }
        }
        return Collections.unmodifiableSet(loaded);
    }

    public List<KeywordDefinition> getDefaultKeywords() {
        return defaultKeywords;
    }

    public Set<String> getStopwords() {
        return stopwords;
    }

    /**
     * Merges user query tokens (higher weight) with default 3C keywords without duplicates.
     */
    public List<KeywordDefinition> buildKeywordsForQuery(String query) {
        Map<String, KeywordDefinition> merged = new LinkedHashMap<>();
        if (query != null && !query.isBlank()) {
            for (String token : query.trim().split("\\s+")) {
                if (token.isBlank()) continue;
                boolean asciiShort = token.matches("[A-Za-z0-9\\-]+") && token.length() <= 3;
                merged.put(
                        token.toLowerCase(Locale.ROOT),
                        new KeywordDefinition("使用者查詢", token, properties.userQueryWeight(), asciiShort)
                );
            }
        }
        for (KeywordDefinition def : defaultKeywords) {
            merged.putIfAbsent(def.name().toLowerCase(Locale.ROOT), def);
        }
        return new ArrayList<>(merged.values());
    }
}
