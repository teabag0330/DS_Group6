package com.example.search.config;

import com.example.search.model.KeywordDefinition;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Loads unified multilingual keywords.json (common + zh_tw / zh_cn / en + topicTerms)
 * and stopwords.txt at startup, and builds per-query keyword lists.
 */
@Component
public class KeywordCatalog {
    private static final String LANG_COMMON = "common";

    private final Map<QueryLanguage, List<KeywordDefinition>> keywordsByLanguage;
    private final Map<QueryLanguage, List<String>> topicTermsByLanguage;
    private final Set<String> topicCapTerms;
    private final Set<String> stopwords;
    private final SearchProperties properties;

    public KeywordCatalog(ObjectMapper objectMapper, SearchProperties properties) throws IOException {
        this.properties = properties;
        this.keywordsByLanguage = new EnumMap<>(QueryLanguage.class);
        this.topicTermsByLanguage = new EnumMap<>(QueryLanguage.class);
        this.topicCapTerms = new HashSet<>();
        loadUnifiedCatalog(objectMapper);
        this.stopwords = loadStopwords();
    }

    private void loadUnifiedCatalog(ObjectMapper objectMapper) throws IOException {
        ClassPathResource resource = new ClassPathResource("keywords.json");
        try (var is = resource.getInputStream()) {
            CatalogFile catalog = objectMapper.readValue(is, CatalogFile.class);

            Map<String, List<String>> rawTopics = catalog.topicTerms() == null ? Map.of() : catalog.topicTerms();
            for (QueryLanguage lang : QueryLanguage.values()) {
                List<String> terms = rawTopics.getOrDefault(lang.jsonKey(), List.of());
                topicTermsByLanguage.put(lang, List.copyOf(terms));
                if (!terms.isEmpty() && terms.get(0) != null && !terms.get(0).isBlank()) {
                    topicCapTerms.add(terms.get(0).trim().toLowerCase(Locale.ROOT));
                }
            }
            if (catalog.topicSynonyms() != null) {
                for (String syn : catalog.topicSynonyms()) {
                    if (syn != null && !syn.isBlank()) {
                        topicCapTerms.add(syn.trim().toLowerCase(Locale.ROOT));
                    }
                }
            }

            List<KeywordEntry> entries = catalog.keywords() == null ? List.of() : catalog.keywords();
            List<KeywordEntry> common = entries.stream()
                    .filter(e -> LANG_COMMON.equalsIgnoreCase(e.lang()))
                    .toList();

            for (QueryLanguage lang : QueryLanguage.values()) {
                Map<String, KeywordDefinition> dedup = new LinkedHashMap<>();
                for (KeywordEntry entry : common) {
                    addEntry(dedup, entry);
                }
                for (KeywordEntry entry : entries) {
                    if (lang.jsonKey().equalsIgnoreCase(entry.lang())) {
                        addEntry(dedup, entry);
                    }
                }
                keywordsByLanguage.put(lang, List.copyOf(dedup.values()));
            }
        }
    }

    private static void addEntry(Map<String, KeywordDefinition> dedup, KeywordEntry entry) {
        if (entry == null || entry.name() == null || entry.name().isBlank()) {
            return;
        }
        String key = entry.name().trim().toLowerCase(Locale.ROOT);
        dedup.putIfAbsent(key, new KeywordDefinition(
                entry.category() == null ? "" : entry.category(),
                entry.name().trim(),
                entry.weight(),
                entry.wordBoundary()
        ));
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
        return getKeywordsForLanguage(QueryLanguage.ZH_TW);
    }

    public List<KeywordDefinition> getKeywordsForLanguage(QueryLanguage language) {
        QueryLanguage resolved = language == null ? QueryLanguage.ZH_TW : language;
        return keywordsByLanguage.getOrDefault(resolved, List.of());
    }

    public List<String> getTopicTerms(QueryLanguage language) {
        QueryLanguage resolved = language == null ? QueryLanguage.ZH_TW : language;
        return topicTermsByLanguage.getOrDefault(resolved, List.of());
    }

    public String getPrimaryTopicTerm(QueryLanguage language) {
        List<String> terms = getTopicTerms(language);
        return terms.isEmpty() ? "手機" : terms.get(0);
    }

    /**
     * Progressive degradation prefixes per language: 手機 -> 3C -> 科技.
     */
    public List<String> getDegradationPrefixes(QueryLanguage language) {
        QueryLanguage resolved = language == null ? QueryLanguage.ZH_TW : language;
        return switch (resolved) {
            case ZH_TW -> List.of("手機", "3C", "科技");
            case ZH_CN -> List.of("手机", "3C", "科技");
            case EN -> List.of("cellphone", "3C", "tech");
        };
    }

    public Set<String> getTopicCapTerms() {
        return Collections.unmodifiableSet(topicCapTerms);
    }

    public Set<String> getStopwords() {
        return stopwords;
    }

    /**
     * Legacy helper preserving single-string signature.
     */
    public List<KeywordDefinition> buildKeywordsForQuery(String query) {
        QueryLanguage lang = QueryLanguage.detect(query);
        List<String> tokens = new ArrayList<>();
        if (query != null && !query.isBlank()) {
            for (String token : query.trim().split("\\s+")) {
                if (!token.isBlank()) {
                    tokens.add(token);
                }
            }
        }
        return buildKeywordsForQuery(tokens, lang, false);
    }

    /**
     * Merges user query tokens (with higher weight), optional implicit topic terms,
     * and language-appropriate default 3C keywords without duplicates.
     */
    public List<KeywordDefinition> buildKeywordsForQuery(
            List<String> queryTerms,
            QueryLanguage language,
            boolean includeImplicitTopics
    ) {
        Map<String, KeywordDefinition> merged = new LinkedHashMap<>();
        if (queryTerms != null) {
            for (String token : queryTerms) {
                if (token == null || token.isBlank()) continue;
                String clean = token.trim();
                boolean asciiShort = isShortAscii(clean);
                merged.putIfAbsent(
                        clean.toLowerCase(Locale.ROOT),
                        new KeywordDefinition("使用者查詢", clean, properties.userQueryWeight(), asciiShort)
                );
            }
        }

        List<KeywordDefinition> langDefaults = getKeywordsForLanguage(language);
        for (KeywordDefinition def : langDefaults) {
            merged.putIfAbsent(def.name().toLowerCase(Locale.ROOT), def);
        }

        if (includeImplicitTopics) {
            for (String topic : getTopicTerms(language)) {
                if (topic == null || topic.isBlank()) continue;
                String key = topic.trim().toLowerCase(Locale.ROOT);
                merged.putIfAbsent(key, new KeywordDefinition("預設3C主題詞", topic.trim(), 3.5, isShortAscii(topic.trim())));
            }
        }

        return new ArrayList<>(merged.values());
    }

    private static boolean isShortAscii(String token) {
        return token.matches("[A-Za-z0-9\\-]+") && token.length() <= 3;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CatalogFile(
            Map<String, List<String>> topicTerms,
            List<String> topicSynonyms,
            List<KeywordEntry> keywords
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KeywordEntry(
            String lang,
            String category,
            String name,
            double weight,
            boolean wordBoundary
    ) {}
}
