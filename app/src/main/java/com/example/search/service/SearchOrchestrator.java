package com.example.search.service;

import com.example.search.config.KeywordCatalog;
import com.example.search.model.Keyword;
import com.example.search.model.SearchResponse;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.phase1.OpenAiQueryService;
import com.example.search.phase2.TavilySearchService;
import com.example.search.phase3.SiteScoringService;
import com.example.search.phase4.LcsSuggester;
import com.example.search.phase4.RankingService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * ============================================================================
 * 【主控總指揮官】依序串起 Phase 1 → Phase 2 → Phase 3 → Phase 4
 * ============================================================================
 * 新手閱讀指南（由上往下看 search() 方法）：
 *   - Phase 1（OpenAiQueryService）：OpenAI gpt-4o-mini 切詞與 3C 判斷 + LCS 檢查。
 *   - Phase 2（TavilySearchService）：向 Tavily 搜尋（直取 raw_content）；非 3C 先搜「手機+詞」，不足再搜「原查詢」。
 *   - Phase 3（SiteScoringService）：用 parallelStream() 平行對每個網站建立 2 層 WebTree 與 WordCounter 計分。
 *   - Phase 4（RankingService + LcsSuggester）：手寫 MaxHeap 取 Top-K，並推薦相關搜尋詞。
 */
@Service
public class SearchOrchestrator {
    public static final int DEFAULT_MAX_RESULTS = 10;
    public static final int MIN_3C_RESULTS = 3;
    public static final double MIN_3C_SCORE = 15.0;

    private final OpenAiQueryService phase1Ai;
    private final TavilySearchService phase2Search;
    private final SiteScoringService phase3Scoring;
    private final RankingService phase4Ranking;
    private final KeywordCatalog keywordCatalog;

    public SearchOrchestrator(
            OpenAiQueryService phase1Ai,
            TavilySearchService phase2Search,
            SiteScoringService phase3Scoring,
            RankingService phase4Ranking,
            KeywordCatalog keywordCatalog
    ) {
        this.phase1Ai = phase1Ai;
        this.phase2Search = phase2Search;
        this.phase3Scoring = phase3Scoring;
        this.phase4Ranking = phase4Ranking;
        this.keywordCatalog = keywordCatalog;
    }

    public String providerName() {
        return phase2Search.providerName();
    }

    public SearchResponse search(String query, Integer requestedTopK) {
        long startAll = System.nanoTime();
        int topK = (requestedTopK == null) ? DEFAULT_MAX_RESULTS : Math.max(1, Math.min(requestedTopK, 20));

        // ====================================================================
        // Phase 1｜OpenAI gpt-4o-mini 切詞與 3C 判定 + LCS 檢查
        // ====================================================================
        OpenAiQueryService.Result aiResult = phase1Ai.preprocess(query);
        long afterPhase1 = System.nanoTime();

        List<String> queryTerms = aiResult.termStrings();
        List<Keyword.Definition> keywords = keywordCatalog.buildKeywordsForQuery(queryTerms);
        Set<String> queryTermSet = new LinkedHashSet<>(queryTerms);
        Set<String> topicCapTerms = keywordCatalog.getTopicCapTerms();

        // ====================================================================
        // Phase 2 & Phase 3｜精簡兩層檢索（「手機」優先 → 不足再搜「原查詢」）+ 平行爬樹計分
        // ====================================================================
        List<TierQuery> tierPlan = buildTierPlan(aiResult);
        Map<String, WebTree> treesByUrl = new LinkedHashMap<>();
        List<SearchResponse.CandidateSnapshot> allCandidates = new ArrayList<>();
        List<SearchResponse.DegradationStep> degradationSteps = new ArrayList<>();

        long phase2SearchNanos = 0L;
        long phase3ScoringNanos = 0L;
        String finalUsedQuery = aiResult.effectiveQuery();
        int rankCounter = 0;

        for (int i = 0; i < tierPlan.size(); i++) {
            TierQuery tier = tierPlan.get(i);

            // Step 2：向 Tavily 搜尋（已包含 include_raw_content: true）
            long tSearch = System.nanoTime();
            List<TavilySearchService.Candidate> raw = phase2Search.search(tier.query(), DEFAULT_MAX_RESULTS);
            phase2SearchNanos += (System.nanoTime() - tSearch);

            // 去重並保留尚未計分過的新站點
            List<TavilySearchService.Candidate> newSites = new ArrayList<>();
            for (TavilySearchService.Candidate c : raw) {
                String urlKey = normalizeUrl(c.url());
                if (urlKey.isEmpty() || treesByUrl.containsKey(urlKey)) continue;
                rankCounter++;
                TavilySearchService.Candidate numbered = new TavilySearchService.Candidate(
                        c.title(), c.url(), c.snippet(), c.rawContent(), rankCounter
                );
                treesByUrl.put(urlKey, null);
                newSites.add(numbered);
                allCandidates.add(new SearchResponse.CandidateSnapshot(rankCounter, tier.tierName(), c.title(), c.url()));
            }

            // Step 3：用極簡的 parallelStream() 同時幫這批網站建 2 層 WebTree 與計分
            long tScore = System.nanoTime();
            if (!newSites.isEmpty()) {
                List<WebTree> scored = newSites.parallelStream()
                        .map(site -> {
                            WebTree tree = phase3Scoring.buildAndScoreSite(site, keywords, queryTermSet, topicCapTerms);
                            tree.setSourceTier(tier.tierName());
                            return tree;
                        })
                        .toList();
                for (WebTree tree : scored) {
                    treesByUrl.put(normalizeUrl(tree.getRoot().getPage().url()), tree);
                }
            }
            phase3ScoringNanos += (System.nanoTime() - tScore);

            int cumulative3cHits = count3cHits(treesByUrl.values());
            boolean isLastTier = (i == tierPlan.size() - 1);
            boolean shouldStop = aiResult.overallIs3c() || cumulative3cHits >= MIN_3C_RESULTS || isLastTier;

            degradationSteps.add(new SearchResponse.DegradationStep(
                    tier.tierName(), tier.query(), raw.size(), newSites.size(), cumulative3cHits, shouldStop
            ));
            finalUsedQuery = (i == 0) ? tier.query() : (tierPlan.get(0).query() + " → " + tier.query());

            if (shouldStop) break;
        }
        treesByUrl.values().removeIf(tree -> tree == null);

        // ====================================================================
        // Phase 4｜手寫 MaxHeap 取 Top-K + LCS 相關詞推薦
        // ====================================================================
        long tPhase4 = System.nanoTime();
        List<WebTree> rankedTrees = phase4Ranking.rank(new ArrayList<>(treesByUrl.values()), topK);
        List<String> relatedKeywords = LcsSuggester.deriveRelated(
                rankedTrees, aiResult.rawQuery(), keywordCatalog.getStopwords(), LcsSuggester.DEFAULT_LIMIT
        );
        long endAll = System.nanoTime();

        SearchResponse.AiPreprocessSummary aiSummary = new SearchResponse.AiPreprocessSummary(
                "統一詞庫", aiResult.rawQuery(), finalUsedQuery, aiResult.terms(),
                aiResult.overallIs3c(), aiResult.lcsScore(), aiResult.retryCount(),
                aiResult.elapsedMs(), aiResult.status(), aiResult.model(), aiResult.errorDetail()
        );

        SearchResponse.DebugTrace debugTrace = new SearchResponse.DebugTrace(
                toMs(endAll - startAll), toMs(afterPhase1 - startAll),
                toMs(phase2SearchNanos), toMs(phase3ScoringNanos), toMs(endAll - tPhase4),
                allCandidates.size(), keywords.size(), List.copyOf(queryTermSet),
                degradationSteps, allCandidates
        );

        return new SearchResponse(
                aiResult.rawQuery(), phase2Search.providerName(), relatedKeywords,
                buildResultList(rankedTrees), null, aiSummary, debugTrace
        );
    }

    /** 3C 查詢直接搜；非 3C 查詢只分兩層：「手機 + 查詢（或焦點詞）」→「原查詢」 */
    private static List<TierQuery> buildTierPlan(OpenAiQueryService.Result aiResult) {
        String joined = String.join(" ", aiResult.termStrings()).trim();
        if (joined.isEmpty()) joined = aiResult.rawQuery();

        if (aiResult.overallIs3c()) {
            return List.of(new TierQuery("DIRECT_3C", joined));
        }
        String target = (aiResult.focusTerm() != null && !aiResult.focusTerm().isBlank())
                ? aiResult.focusTerm() : joined;
        return List.of(
                new TierQuery(KeywordCatalog.PRIMARY_TOPIC_TERM, KeywordCatalog.PRIMARY_TOPIC_TERM + " " + target),
                new TierQuery("非科技", aiResult.rawQuery())
        );
    }

    private static int count3cHits(Iterable<WebTree> trees) {
        int hits = 0;
        for (WebTree t : trees) {
            if (t == null) continue;
            WebPageResult root = t.getRoot().getPage();
            if (root.hardware3cScore() >= MIN_3C_SCORE && root.hardware3cDistinctCount() >= 3) hits++;
        }
        return hits;
    }

    private static List<SearchResponse.RankedSiteResult> buildResultList(List<WebTree> rankedTrees) {
        List<SearchResponse.RankedSiteResult> results = new ArrayList<>();
        for (int i = 0; i < rankedTrees.size(); i++) {
            WebTree tree = rankedTrees.get(i);
            WebPageResult root = tree.getRoot().getPage();

            List<SearchResponse.SubpageSummary> subpages = new ArrayList<>();
            for (WebNode n : tree.getAllSubpageNodes()) {
                subpages.add(new SearchResponse.SubpageSummary(
                        n.getDepth(), n.getPage().title(), n.getPage().url(),
                        n.getPage().pageScore(), n.getDecayedContribution(),
                        n.getPage().fetched(), n.getPage().fetchError()
                ));
            }

            WebTree.ScoreBreakdown bd = tree.getScoreBreakdown();
            SearchResponse.ScoreBreakdownSummary breakdown = (bd == null) ? null : new SearchResponse.ScoreBreakdownSummary(
                    bd.treeScore(), bd.hardware3cScore(), bd.marketingDiscount(),
                    bd.negativeDistinctCount(), bd.queryCapTriggered(), bd.positiveCapTriggered(), bd.sourceTier()
            );

            results.add(new SearchResponse.RankedSiteResult(
                    i + 1, tree.getSearchRank(), root.title(), root.url(),
                    tree.getFinalScore(), root.pageScore(), root.titleScore(),
                    subpages.size(), root.fetched(), root.fetchError(),
                    root.snippet(), breakdown, root.matches(), subpages
            ));
        }
        return results;
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase(Locale.ROOT);
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private static long toMs(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, nanos));
    }

    private record TierQuery(String tierName, String query) {}
}
