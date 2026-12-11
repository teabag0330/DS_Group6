package com.example.search.service;

import com.example.search.config.SearchProperties;
import com.example.search.model.Keyword;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordList;
import com.example.search.model.KeywordMatch;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 05 WordCounter ｜ 純文字關鍵字計分核心
 * 使用自製 KeywordList（單向 Linked List）儲存命中關鍵字並計算總分，
 * 搭配 countCap、titleCountCap、5:1 搜尋字詞上限與單詞/Input 分數上限。
 */
@Service
public class WordCounter {
    private final int countCap;
    private final int titleCountCap;
    private final double titleMultiplier;
    private final int queryToDefaultRatio;
    private final double maxKeywordScore;
    private final double maxInputScore;

    private static final Set<String> DOMAIN_NEUTRAL_CATEGORIES = Set.of(
            "真實心得", "真实心得", "比較資訊", "比较资讯", "comparison"
    );
    private static final Set<String> AMBIGUOUS_DOMAIN_NAMES = Set.of(
            "溫度", "温度", "temperature", "蘋果", "苹果"
    );

    public record PageScoreSummary(
            List<KeywordMatch> matches,
            double pageScore,
            double titleScore,
            double default3cScore,
            int default3cDistinctCount,
            double hardware3cScore,
            int hardware3cDistinctCount,
            int positiveCount,
            int negativeCount,
            boolean queryCapTriggered,
            boolean scoreCapTriggered,
            Set<String> matchedQueryTerms
    ) {}

    public WordCounter(SearchProperties properties) {
        this.countCap = properties.countCap();
        this.titleCountCap = properties.titleCountCap();
        this.titleMultiplier = properties.titleMultiplier();
        this.queryToDefaultRatio = properties.queryToDefaultRatio();
        this.maxKeywordScore = properties.maxKeywordScore();
        this.maxInputScore = properties.maxInputScore();
    }

    /** Simple count helper preserving unit-test contract. */
    public List<KeywordMatch> countMatches(String plainText, List<KeywordDefinition> keywords) {
        return scorePage("", plainText, keywords, Set.of()).matches();
    }

    /**
     * Full page scorer backed by {@link KeywordList}.
     */
    public PageScoreSummary scorePage(
            String title,
            String plainText,
            List<KeywordDefinition> keywords,
            Set<String> queryTermNames
    ) {
        if ((plainText == null || plainText.isBlank()) && (title == null || title.isBlank())) {
            return new PageScoreSummary(List.of(), 0.0, 0.0, 0.0, 0, 0.0, 0, 0, 0, false, false, Set.of());
        }
        if (keywords == null || keywords.isEmpty()) {
            return new PageScoreSummary(List.of(), 0.0, 0.0, 0.0, 0, 0.0, 0, 0, 0, false, false, Set.of());
        }

        String safeText = plainText == null ? "" : plainText;
        String lowerText = safeText.toLowerCase(Locale.ROOT);
        String safeTitle = title == null ? "" : title;
        String lowerTitle = safeTitle.toLowerCase(Locale.ROOT);
        Set<String> normalizedQueryTerms = normalizeSet(queryTermNames);

        int[] rawBodyCounts = new int[keywords.size()];
        int[] cappedBodyCounts = new int[keywords.size()];
        int[] titleCounts = new int[keywords.size()];
        int defaultPositiveTotal = 0;

        for (int i = 0; i < keywords.size(); i++) {
            KeywordDefinition def = keywords.get(i);
            rawBodyCounts[i] = countOccurrences(safeText, lowerText, def);
            cappedBodyCounts[i] = Math.min(rawBodyCounts[i], countCap);
            titleCounts[i] = Math.min(countOccurrences(safeTitle, lowerTitle, def), titleCountCap);

            boolean isQueryTerm = normalizedQueryTerms.contains(def.name().toLowerCase(Locale.ROOT));
            if (!isQueryTerm && def.weight() > 0) {
                defaultPositiveTotal += cappedBodyCounts[i];
            }
        }

        long queryBudget = (long) queryToDefaultRatio * defaultPositiveTotal;
        double remainingInputScoreBudget = maxInputScore;
        boolean queryCapTriggered = false;
        boolean scoreCapTriggered = false;
        double totalTitleScore = 0.0;
        double default3cScore = 0.0;
        int default3cDistinctCount = 0;
        double hardware3cScore = 0.0;
        int hardware3cDistinctCount = 0;
        int positiveCount = 0;
        int negativeCount = 0;
        Set<String> matchedQueryTerms = new LinkedHashSet<>();

        KeywordList keywordList = new KeywordList();

        for (int i = 0; i < keywords.size(); i++) {
            KeywordDefinition def = keywords.get(i);
            String lowerName = def.name().toLowerCase(Locale.ROOT);
            boolean isQueryTerm = normalizedQueryTerms.contains(lowerName);

            int bodyRaw = rawBodyCounts[i];
            int bodyCapped = cappedBodyCounts[i];
            int titleHit = titleCounts[i];

            int usedBody = bodyCapped;
            if (isQueryTerm) {
                usedBody = (int) Math.min(bodyCapped, queryBudget);
                queryBudget -= usedBody;
                if (usedBody < bodyCapped) {
                    queryCapTriggered = true;
                }
            }

            if (bodyRaw <= 0 && titleHit <= 0) {
                continue;
            }

            double bodyScore = usedBody * def.weight();
            double titleHitScore = titleHit * def.weight() * titleMultiplier;
            double kwTotalScore = bodyScore + titleHitScore;

            if (kwTotalScore > maxKeywordScore) {
                kwTotalScore = maxKeywordScore;
                scoreCapTriggered = true;
            } else if (kwTotalScore < -maxKeywordScore) {
                kwTotalScore = -maxKeywordScore;
                scoreCapTriggered = true;
            }

            if (isQueryTerm && kwTotalScore > 0) {
                if (kwTotalScore > remainingInputScoreBudget) {
                    kwTotalScore = remainingInputScoreBudget;
                    scoreCapTriggered = true;
                }
                remainingInputScoreBudget = Math.max(0.0, remainingInputScoreBudget - kwTotalScore);
            }

            double effectiveTitleShare = Math.min(titleHitScore, Math.max(0.0, kwTotalScore));
            totalTitleScore += def.weight() > 0 ? effectiveTitleShare : titleHitScore;

            if (!isQueryTerm && def.weight() > 0) {
                default3cScore += kwTotalScore;
                default3cDistinctCount++;
                if (isStrictHardware3c(def)) {
                    hardware3cScore += kwTotalScore;
                    hardware3cDistinctCount++;
                }
            }

            if (def.weight() > 0) {
                positiveCount += usedBody + titleHit;
            } else if (def.weight() < 0) {
                negativeCount += usedBody + titleHit;
            }

            if (isQueryTerm && (usedBody > 0 || titleHit > 0)) {
                matchedQueryTerms.add(lowerName);
            }

            keywordList.add(new Keyword(def.name(), bodyRaw, usedBody, titleHit, def.weight(), kwTotalScore));
        }

        return new PageScoreSummary(
                keywordList.toMatchList(),
                keywordList.outputScore(),
                totalTitleScore,
                default3cScore,
                default3cDistinctCount,
                hardware3cScore,
                hardware3cDistinctCount,
                positiveCount,
                negativeCount,
                queryCapTriggered,
                scoreCapTriggered,
                matchedQueryTerms
        );
    }

    private static boolean isStrictHardware3c(KeywordDefinition def) {
        if (def.category() != null && DOMAIN_NEUTRAL_CATEGORIES.contains(def.category())) {
            return false;
        }
        return def.name() == null || !AMBIGUOUS_DOMAIN_NAMES.contains(def.name().toLowerCase(Locale.ROOT));
    }

    private static Set<String> normalizeSet(Set<String> terms) {
        if (terms == null || terms.isEmpty()) return Set.of();
        Set<String> set = new LinkedHashSet<>();
        for (String t : terms) {
            if (t != null && !t.isBlank()) {
                set.add(t.trim().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private int countOccurrences(String plainText, String lowerText, KeywordDefinition def) {
        String target = def.name();
        if (target == null || target.isBlank() || plainText.isBlank()) {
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
