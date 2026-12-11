package com.example.search.config;

import com.example.search.model.Keyword;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ============================================================================
 * 【共用詞庫】啟動時一次載入 keywords.json 與 stopwords.txt（不分語言，全部合併共用）
 * ============================================================================
 * 職責：
 *   1. 把 keywords.json 裡所有的正向、負向關鍵字合併成同一份詞庫（不區分繁中/簡中/英文）。
 *   2. 提供非 3C 查詢時要加上的預設主題詞（「手機」），以及受 1:5 上限限制的主題詞集合。
 *   3. 在每次搜尋時，把使用者的查詢字詞以較高權重（userQueryWeight = 8.0）加到最前面。
 */
@Component
public class KeywordCatalog {
    public static final String PRIMARY_TOPIC_TERM = "手機";
    public static final double USER_QUERY_WEIGHT = 8.0;

    private final List<Keyword.Definition> allKeywords;
    private final Set<String> topicCapTerms;
    private final Set<String> stopwords;

    public KeywordCatalog(ObjectMapper objectMapper) throws IOException {
        Set<String> capTerms = new HashSet<>();
        capTerms.add(PRIMARY_TOPIC_TERM.toLowerCase(Locale.ROOT));

        ClassPathResource resource = new ClassPathResource("keywords.json");
        try (var is = resource.getInputStream()) {
            CatalogFile catalog = objectMapper.readValue(is, CatalogFile.class);

            if (catalog.topicSynonyms() != null) {
                for (String syn : catalog.topicSynonyms()) {
                    if (syn != null && !syn.isBlank()) {
                        capTerms.add(syn.trim().toLowerCase(Locale.ROOT));
                    }
                }
            }

            Map<String, Keyword.Definition> dedup = new LinkedHashMap<>();
            if (catalog.keywords() != null) {
                for (KeywordEntry entry : catalog.keywords()) {
                    if (entry == null || entry.name() == null || entry.name().isBlank()) continue;
                    String cleanName = entry.name().trim();
                    String key = cleanName.toLowerCase(Locale.ROOT);
                    dedup.putIfAbsent(key, new Keyword.Definition(
                            entry.category() == null ? "" : entry.category(),
                            cleanName,
                            entry.weight(),
                            entry.wordBoundary()
                    ));
                }
            }
            this.allKeywords = List.copyOf(dedup.values());
        }

        this.topicCapTerms = Collections.unmodifiableSet(capTerms);
        this.stopwords = loadStopwords();
    }

    private static Set<String> loadStopwords() throws IOException {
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

    public List<Keyword.Definition> getAllKeywords() {
        return allKeywords;
    }

    public Set<String> getTopicCapTerms() {
        return topicCapTerms;
    }

    public Set<String> getStopwords() {
        return stopwords;
    }

    /** 把「使用者查詢字詞（權重 8.0）」和「統一關鍵字詞庫」合併，重複的關鍵字只留一次 */
    public List<Keyword.Definition> buildKeywordsForQuery(List<String> queryTerms) {
        Map<String, Keyword.Definition> merged = new LinkedHashMap<>();
        if (queryTerms != null) {
            for (String token : queryTerms) {
                if (token == null || token.isBlank()) continue;
                String clean = token.trim();
                boolean shortAscii = clean.matches("[A-Za-z0-9\\-]+") && clean.length() <= 3;
                merged.putIfAbsent(
                        clean.toLowerCase(Locale.ROOT),
                        new Keyword.Definition("使用者查詢", clean, USER_QUERY_WEIGHT, shortAscii)
                );
            }
        }
        for (Keyword.Definition def : allKeywords) {
            merged.putIfAbsent(def.name().toLowerCase(Locale.ROOT), def);
        }
        return new ArrayList<>(merged.values());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CatalogFile(
            List<String> topicSynonyms,
            List<KeywordEntry> keywords
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KeywordEntry(
            String category,
            String name,
            double weight,
            boolean wordBoundary
    ) {}
}
