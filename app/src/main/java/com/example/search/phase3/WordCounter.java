package com.example.search.phase3;

import com.example.search.model.Keyword;
import com.example.search.model.KeywordList;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ============================================================================
 * 【Phase 3】單頁關鍵字計分核心（防灌水 + 抗營銷反超）
 * ============================================================================
 * 使用課堂核心資料結構 KeywordList（單向 Linked List）記錄命中的關鍵字，並依序執行 6 步計分：
 *   Step 1：計算每個關鍵字在內文（上限 10 次）與標題（上限 2 次）出現次數。
 *   Step 2：套用「主題詞 1:5 上限」（手機/phone 等同義詞合計最多 max(5, 5 × 查詢詞次數)）。
 *   Step 3：套用「查詢詞 5:1 上限」（使用者查詢詞合計最多 5 × 預設正向關鍵字次數）。
 *   Step 4：單一關鍵字得分（內文 + 標題×3）限制在 [-50, +50]，並存入 KeywordList。
 *   Step 5：正向總分超過 250 時，超出部分以 0.1 軟上限壓縮，避免排行榜文靠詞海堆到破千分。
 *   Step 6：依命中的負向營銷詞種類數 k 打折：discount = max(0.20, 1.0 - 0.15 × k)。
 *           最終單頁分數 = (有效正向分 × discount) + 負向總扣分。
 */
@Service
public class WordCounter {
    public static final int COUNT_CAP = 10;
    public static final int TITLE_COUNT_CAP = 2;
    public static final double TITLE_MULTIPLIER = 3.0;
    public static final int QUERY_TO_DEFAULT_RATIO = 5;
    public static final int TOPIC_TO_QUERY_RATIO = 5;
    public static final int TOPIC_MIN_COUNT = 5;
    public static final double MAX_KEYWORD_SCORE = 50.0;
    public static final double MAX_POSITIVE_SCORE = 250.0;
    public static final double MARKETING_DISCOUNT_STEP = 0.15;

    private static final Set<String> DOMAIN_NEUTRAL_CATEGORIES = Set.of(
            "真實心得", "真实心得", "比較資訊", "比较资讯", "comparison"
    );
    private static final Set<String> AMBIGUOUS_DOMAIN_NAMES = Set.of(
            "溫度", "温度", "temperature", "蘋果", "苹果"
    );

    public record PageScoreSummary(
            List<Keyword.Match> matches,
            double pageScore,
            double titleScore,
            double hardware3cScore,
            int hardware3cDistinctCount,
            int negativeDistinctCount,
            double marketingDiscount,
            boolean queryCapTriggered,
            boolean positiveCapTriggered
    ) {}

    public List<Keyword.Match> countMatches(String plainText, List<Keyword.Definition> keywords) {
        return scorePage("", plainText, keywords, Set.of(), Set.of()).matches();
    }

    public PageScoreSummary scorePage(
            String title,
            String plainText,
            List<Keyword.Definition> keywords,
            Set<String> queryTermNames
    ) {
        return scorePage(title, plainText, keywords, queryTermNames, Set.of());
    }

    /** 【Phase 3 核心計分方法】計算單一網頁的分數與命中明細 */
    public PageScoreSummary scorePage(
            String title,
            String plainText,
            List<Keyword.Definition> keywords,
            Set<String> queryTermNames,
            Set<String> topicTermNames
    ) {
        if ((plainText == null || plainText.isBlank()) && (title == null || title.isBlank())) {
            return new PageScoreSummary(List.of(), 0.0, 0.0, 0.0, 0, 0, 1.0, false, false);
        }
        if (keywords == null || keywords.isEmpty()) {
            return new PageScoreSummary(List.of(), 0.0, 0.0, 0.0, 0, 0, 1.0, false, false);
        }

        String lowerText = (plainText == null ? "" : plainText).toLowerCase(Locale.ROOT);
        String lowerTitle = (title == null ? "" : title).toLowerCase(Locale.ROOT);
        Set<String> normalizedQueryTerms = normalizeSet(queryTermNames);

        Set<String> normalizedTopicTerms = new LinkedHashSet<>();
        for (String t : normalizeSet(topicTermNames)) {
            if (!normalizedQueryTerms.contains(t)) {
                normalizedTopicTerms.add(t);
            }
        }

        // Step 1：統計每個關鍵字在內文與標題出現的次數
        int[] rawBodyCounts = new int[keywords.size()];
        int[] cappedBodyCounts = new int[keywords.size()];
        int[] titleCounts = new int[keywords.size()];
        int queryRawTotal = 0;

        for (int i = 0; i < keywords.size(); i++) {
            Keyword.Definition def = keywords.get(i);
            rawBodyCounts[i] = countOccurrences(lowerText, def);
            cappedBodyCounts[i] = Math.min(rawBodyCounts[i], COUNT_CAP);
            titleCounts[i] = Math.min(countOccurrences(lowerTitle, def), TITLE_COUNT_CAP);

            if (normalizedQueryTerms.contains(def.name().toLowerCase(Locale.ROOT))) {
                queryRawTotal += rawBodyCounts[i];
            }
        }

        // Step 2：主題詞 1:5 上限（手機/手机/cellphone/phone/smartphone 共享預算）
        if (!normalizedTopicTerms.isEmpty()) {
            long topicBudget = Math.max(TOPIC_MIN_COUNT, (long) TOPIC_TO_QUERY_RATIO * queryRawTotal);
            for (int i = 0; i < keywords.size(); i++) {
                Keyword.Definition def = keywords.get(i);
                if (cappedBodyCounts[i] <= 0 || def.weight() <= 0) continue;
                if (normalizedTopicTerms.contains(def.name().toLowerCase(Locale.ROOT))) {
                    int allowed = (int) Math.min(cappedBodyCounts[i], topicBudget);
                    topicBudget -= allowed;
                    cappedBodyCounts[i] = allowed;
                }
            }
        }

        // Step 3：計算預設正向關鍵字總次數，決定「使用者查詢字詞 5:1」可用額度
        int defaultPositiveTotal = 0;
        for (int i = 0; i < keywords.size(); i++) {
            Keyword.Definition def = keywords.get(i);
            boolean isQueryTerm = normalizedQueryTerms.contains(def.name().toLowerCase(Locale.ROOT));
            if (!isQueryTerm && def.weight() > 0) {
                defaultPositiveTotal += cappedBodyCounts[i];
            }
        }

        // Step 4：逐一計分（單詞上限 ±50）並放進自製 KeywordList
        long queryBudget = (long) QUERY_TO_DEFAULT_RATIO * defaultPositiveTotal;
        boolean queryCapTriggered = false;
        double totalTitleScore = 0.0;
        double hardware3cScore = 0.0;
        int hardware3cDistinctCount = 0;
        double rawPositiveScore = 0.0;
        double negativeScore = 0.0;
        int negativeDistinctCount = 0;

        KeywordList keywordList = new KeywordList();

        for (int i = 0; i < keywords.size(); i++) {
            Keyword.Definition def = keywords.get(i);
            boolean isQueryTerm = normalizedQueryTerms.contains(def.name().toLowerCase(Locale.ROOT));

            int bodyRaw = rawBodyCounts[i];
            int bodyCapped = cappedBodyCounts[i];
            int titleHit = titleCounts[i];

            int usedBody = bodyCapped;
            if (isQueryTerm) {
                usedBody = (int) Math.min(bodyCapped, queryBudget);
                queryBudget -= usedBody;
                if (usedBody < bodyCapped) queryCapTriggered = true;
            }

            if (bodyRaw <= 0 && titleHit <= 0) continue;

            double bodyScore = usedBody * def.weight();
            double titleHitScore = titleHit * def.weight() * TITLE_MULTIPLIER;
            double kwTotalScore = Math.max(-MAX_KEYWORD_SCORE, Math.min(MAX_KEYWORD_SCORE, bodyScore + titleHitScore));

            double effectiveTitleShare = Math.min(titleHitScore, Math.max(0.0, kwTotalScore));
            totalTitleScore += def.weight() > 0 ? effectiveTitleShare : titleHitScore;

            if (kwTotalScore > 0) {
                rawPositiveScore += kwTotalScore;
                if (!isQueryTerm && isStrictHardware3c(def)) {
                    hardware3cScore += kwTotalScore;
                    hardware3cDistinctCount++;
                }
            } else if (kwTotalScore < 0) {
                negativeScore += kwTotalScore;
                negativeDistinctCount++;
            }

            keywordList.add(new Keyword(def.name(), bodyRaw, usedBody, titleHit, def.weight(), kwTotalScore));
        }

        // Step 5：正向總分軟上限（超過 250 分的部分只留 10%）
        boolean positiveCapTriggered = rawPositiveScore > MAX_POSITIVE_SCORE;
        double effectivePositive = positiveCapTriggered
                ? MAX_POSITIVE_SCORE + 0.1 * (rawPositiveScore - MAX_POSITIVE_SCORE)
                : rawPositiveScore;

        // Step 6：抗營銷純度折扣（每多命中 1 種負向營銷詞，正向總分打 85 折，最低 2 折）
        double marketingDiscount = negativeDistinctCount > 0
                ? Math.max(0.20, 1.0 - MARKETING_DISCOUNT_STEP * negativeDistinctCount)
                : 1.0;

        double pageScore = (effectivePositive * marketingDiscount) + negativeScore;

        return new PageScoreSummary(
                keywordList.toMatchList(), pageScore, totalTitleScore,
                hardware3cScore, hardware3cDistinctCount, negativeDistinctCount,
                marketingDiscount, queryCapTriggered, positiveCapTriggered
        );
    }

    private static boolean isStrictHardware3c(Keyword.Definition def) {
        if (def.category() != null && DOMAIN_NEUTRAL_CATEGORIES.contains(def.category())) return false;
        return def.name() == null || !AMBIGUOUS_DOMAIN_NAMES.contains(def.name().toLowerCase(Locale.ROOT));
    }

    private static Set<String> normalizeSet(Set<String> terms) {
        if (terms == null || terms.isEmpty()) return Set.of();
        Set<String> set = new LinkedHashSet<>();
        for (String t : terms) {
            if (t != null && !t.isBlank()) set.add(t.trim().toLowerCase(Locale.ROOT));
        }
        return set;
    }

    /** 單純用 indexOf 數關鍵字出現次數；英文詞檢查前後不能是英文字母 */
    private int countOccurrences(String lowerText, Keyword.Definition def) {
        String target = def.name();
        if (target == null || target.isBlank() || lowerText.isEmpty()) return 0;
        String lowerKey = target.trim().toLowerCase(Locale.ROOT);
        if (lowerKey.isEmpty()) return 0;

        boolean checkBoundary = def.wordBoundary();
        boolean checkLeft = checkBoundary && isAsciiLetter(lowerKey.charAt(0));
        boolean checkRight = checkBoundary && isAsciiLetter(lowerKey.charAt(lowerKey.length() - 1));

        int count = 0;
        int from = 0;
        int idx;
        while ((idx = lowerText.indexOf(lowerKey, from)) != -1) {
            int end = idx + lowerKey.length();
            boolean leftOk = !checkLeft || idx == 0 || !isAsciiLetter(lowerText.charAt(idx - 1));
            boolean rightOk = !checkRight || end == lowerText.length() || !isAsciiLetter(lowerText.charAt(end));
            if (leftOk && rightOk) {
                count++;
                from = end;
            } else {
                from = idx + 1;
            }
        }
        return count;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }
}
