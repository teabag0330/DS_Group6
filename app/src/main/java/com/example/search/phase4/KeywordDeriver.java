package com.example.search.phase4;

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
 * ============================================================================
 * 【Phase 4】衍生相關詞產生器（提供前端「相關搜尋」標籤）
 * ============================================================================
 * 分兩步產生最多 derivedLimit（預設 6）個推薦詞：
 *   1. 優先採用 LcsSuggester 從不同網站標題算出的共同子字串（排除停用詞）。
 *   2. 如果湊不滿 6 個，再從排名前 3 名網站的全文裡，挑出現次數最多的中英文詞彙補滿。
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

        int limit = properties.derivedLimit();
        Set<String> seenLower = new LinkedHashSet<>();
        List<String> result = new ArrayList<>();

        // Step 4.3-A：優先放跨站標題 LCS 推薦詞
        for (String term : LcsSuggester.suggest(originalQuery, topTrees, limit)) {
            String lower = term.toLowerCase(Locale.ROOT);
            if (!stopwords.contains(lower) && seenLower.add(lower)) {
                result.add(term);
                if (result.size() >= limit) {
                    return result;
                }
            }
        }

        // Step 4.3-B：不夠的話，從前 3 名網站正文裡統計高頻詞補位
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
                if (stopwords.contains(lower) || queryTokens.contains(lower)) continue;
                freq.merge(lower, 1, Integer::sum);
                display.putIfAbsent(lower, token);
            }
        }

        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(freq.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        for (Map.Entry<String, Integer> entry : sorted) {
            if (result.size() >= limit) break;
            if (seenLower.add(entry.getKey())) {
                result.add(display.get(entry.getKey()));
            }
        }
        return result;
    }
}
