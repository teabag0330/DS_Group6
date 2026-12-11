package com.example.search.service;

import com.example.search.config.KeywordCatalog;
import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.QueryPreprocessResult;
import com.example.search.model.SearchCandidate;
import com.example.search.model.SearchResponse;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.phase1.GeminiQueryService;
import com.example.search.phase2.TavilySearchProvider;
import com.example.search.phase3.SiteScoringService;
import com.example.search.phase4.KeywordDeriver;
import com.example.search.phase4.RankingService;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * ============================================================================
 * 【主控總指揮官】依序串起 Phase 1 → Phase 2 → Phase 3 → Phase 4
 * ============================================================================
 * 新手閱讀指南：從 search() 方法由上往下看，就能看懂整個搜尋引擎的完整流程！
 *   - Phase 1（GeminiQueryService）：判斷語言、AI 切詞與 3C 判定、LCS 驗證。
 *   - Phase 2（TavilySearchProvider）：呼叫 Tavily 取得候選網址（非 3C 採快速兩階段降級）。
 *   - Phase 3（SiteScoringService）：平行抓取主頁與最多 2 層子網頁，用 WordCounter 與 WebTree 計分。
 *   - Phase 4（RankingService + KeywordDeriver）：用 MaxHeap 取 Top-K，並產生相關搜尋詞。
 */
@Service
public class SearchOrchestrator {
    private static final int STAGE2_3C_CAP = 2;
    private static final int STAGE2_TECH_CAP = 2;
    private static final int STAGE2_MAX_TOTAL_SITES = 10;

    private final GeminiQueryService phase1AiService;
    private final TavilySearchProvider phase2SearchService;
    private final SiteScoringService phase3SiteScoringService;
    private final RankingService phase4RankingService;
    private final KeywordDeriver phase4KeywordDeriver;
    private final KeywordCatalog keywordCatalog;
    private final SearchProperties properties;

    // Virtual Threads：每個網站開一條輕量執行緒同時去抓，不用像固定執行緒池那樣排隊
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public SearchOrchestrator(
            GeminiQueryService phase1AiService,
            TavilySearchProvider phase2SearchService,
            SiteScoringService phase3SiteScoringService,
            RankingService phase4RankingService,
            KeywordDeriver phase4KeywordDeriver,
            KeywordCatalog keywordCatalog,
            SearchProperties properties
    ) {
        this.phase1AiService = phase1AiService;
        this.phase2SearchService = phase2SearchService;
        this.phase3SiteScoringService = phase3SiteScoringService;
        this.phase4RankingService = phase4RankingService;
        this.phase4KeywordDeriver = phase4KeywordDeriver;
        this.keywordCatalog = keywordCatalog;
        this.properties = properties;
    }

    public String providerName() {
        return phase2SearchService.providerName();
    }

    public SearchResponse search(String query, Integer requestedTopK) {
        long startAll = System.nanoTime();
        int topK = (requestedTopK == null) ? properties.topK() : Math.max(1, Math.min(requestedTopK, 20));

        // ====================================================================
        // Phase 1｜語言偵測 + OpenAI/Gemini 切詞 + LCS 檢查
        // ====================================================================
        QueryPreprocessResult aiResult = phase1AiService.preprocess(query);
        long afterPhase1 = System.nanoTime();

        // 依偵測到的語言，組出本次要用的關鍵字詞庫（使用者切詞 + 預設正向/負向關鍵字）
        List<String> queryTerms = aiResult.termStrings();
        List<KeywordDefinition> keywords = keywordCatalog.buildKeywordsForQuery(
                queryTerms,
                aiResult.detectedLanguage(),
                !aiResult.overallIs3c()
        );
        Set<String> queryTermSet = new LinkedHashSet<>(queryTerms);
        Set<String> topicCapTerms = keywordCatalog.getTopicCapTerms();

        // ====================================================================
        // Phase 2 & Phase 3｜快速兩階段 3C 降級搜尋 + 2 層 WebTree 抓頁計分
        // ====================================================================
        List<TierQuery> tierPlan = buildTierPlan(aiResult);
        Map<String, WebTree> treesByUrl = new LinkedHashMap<>();
        Set<String> blockedHosts = ConcurrentHashMap.newKeySet(); // 記錄 403/429 網站，避免重複硬撞
        List<SearchResponse.CandidateSnapshot> allCandidates = new ArrayList<>();
        List<SearchResponse.DegradationStep> degradationSteps = new ArrayList<>();

        long phase2SearchNanos = 0L;
        long phase3ScoringNanos = 0L;
        int rankCounter = 0;

        // ---- Stage 1：直接搜（若本身是 3C），或先搜第 1 層「手機 + 關鍵字」 ----
        TierQuery stage1Tier = tierPlan.get(0);

        long tSearch1 = System.nanoTime();
        List<SearchCandidate> stage1Raw = phase2SearchService.search(stage1Tier.query(), properties.maxResults());
        phase2SearchNanos += (System.nanoTime() - tSearch1);

        List<TaggedCandidate> stage1Batch = new ArrayList<>();
        for (SearchCandidate c : stage1Raw) {
            String urlKey = normalizeUrl(c.url());
            if (urlKey.isEmpty() || treesByUrl.containsKey(urlKey)) continue;
            rankCounter++;
            treesByUrl.put(urlKey, null); // 先佔位，避免重複抓同一個網址
            SearchCandidate numbered = new SearchCandidate(c.title(), c.url(), c.snippet(), rankCounter);
            stage1Batch.add(new TaggedCandidate(stage1Tier.tierName(), numbered));
            allCandidates.add(new SearchResponse.CandidateSnapshot(rankCounter, stage1Tier.tierName(), c.title(), c.url()));
        }

        long tScore1 = System.nanoTime();
        runPhase3ScoringBatch(stage1Batch, keywords, queryTermSet, topicCapTerms, blockedHosts, treesByUrl);
        phase3ScoringNanos += (System.nanoTime() - tScore1);

        // 檢查 Stage 1 累計找到幾筆「純硬體 3C 達標網頁」
        int stage1Hits = count3cHits(treesByUrl.values());
        boolean stopAtStage1 = aiResult.overallIs3c()
                || stage1Hits >= properties.min3cResults()
                || tierPlan.size() <= 1;

        degradationSteps.add(new SearchResponse.DegradationStep(
                stage1Tier.tierName(), stage1Tier.query(), stage1Raw.size(),
                stage1Batch.size(), stage1Hits, stopAtStage1
        ));
        String finalUsedQuery = stage1Tier.query();

        // ---- Stage 2：如果 Stage 1 還不夠 3C（例：清明上河圖、三角初華）----
        // 把剩下的「3C、科技、非科技」一起平行送給 Tavily，合併成單一輪 Phase 3 爬蟲，大幅節省時間！
        if (!stopAtStage1) {
            List<TierQuery> remainingTiers = tierPlan.subList(1, tierPlan.size());

            // 1) 平行呼叫 Tavily
            long tSearch2 = System.nanoTime();
            List<CompletableFuture<List<SearchCandidate>>> searchFutures = new ArrayList<>();
            for (TierQuery t : remainingTiers) {
                searchFutures.add(CompletableFuture.supplyAsync(
                        () -> phase2SearchService.search(t.query(), properties.maxResults()), executor
                ));
            }
            List<List<SearchCandidate>> stage2RawList = new ArrayList<>();
            for (CompletableFuture<List<SearchCandidate>> f : searchFutures) {
                stage2RawList.add(f.join());
            }
            phase2SearchNanos += (System.nanoTime() - tSearch2);

            // 2) 平均分配名額（3C 最多 2 站、科技最多 2 站、剩餘名額都給非科技原文，總上限 10 站）
            List<TaggedCandidate> stage2Batch = new ArrayList<>();
            Map<String, Integer> addedPerTier = new LinkedHashMap<>();

            for (int i = 0; i < remainingTiers.size(); i++) {
                TierQuery tier = remainingTiers.get(i);
                List<SearchCandidate> raw = stage2RawList.get(i);
                boolean isLastTier = (i == remainingTiers.size() - 1);

                int tierCap;
                if (isLastTier) {
                    tierCap = Math.max(4, STAGE2_MAX_TOTAL_SITES - stage2Batch.size());
                } else {
                    tierCap = (i == 0) ? STAGE2_3C_CAP : STAGE2_TECH_CAP;
                }

                int added = 0;
                for (SearchCandidate c : raw) {
                    if (added >= tierCap || stage2Batch.size() >= STAGE2_MAX_TOTAL_SITES) break;
                    String urlKey = normalizeUrl(c.url());
                    if (urlKey.isEmpty() || treesByUrl.containsKey(urlKey)) continue;
                    rankCounter++;
                    treesByUrl.put(urlKey, null);
                    SearchCandidate numbered = new SearchCandidate(c.title(), c.url(), c.snippet(), rankCounter);
                    stage2Batch.add(new TaggedCandidate(tier.tierName(), numbered));
                    allCandidates.add(new SearchResponse.CandidateSnapshot(rankCounter, tier.tierName(), c.title(), c.url()));
                    added++;
                }
                addedPerTier.put(tier.tierName(), added);
            }

            // 3) 全部 Stage 2 站點合併做一次平行 Phase 3 爬樹計分
            long tScore2 = System.nanoTime();
            runPhase3ScoringBatch(stage2Batch, keywords, queryTermSet, topicCapTerms, blockedHosts, treesByUrl);
            phase3ScoringNanos += (System.nanoTime() - tScore2);

            int total3cHits = count3cHits(treesByUrl.values());
            for (int i = 0; i < remainingTiers.size(); i++) {
                TierQuery tier = remainingTiers.get(i);
                boolean isLast = (i == remainingTiers.size() - 1);
                degradationSteps.add(new SearchResponse.DegradationStep(
                        tier.tierName(), tier.query(), stage2RawList.get(i).size(),
                        addedPerTier.getOrDefault(tier.tierName(), 0), total3cHits, isLast
                ));
            }
            String lastQuery = remainingTiers.get(remainingTiers.size() - 1).query();
            finalUsedQuery = stage1Tier.query() + " → " + lastQuery;
        }
        treesByUrl.values().removeIf(Objects::isNull);

        // ====================================================================
        // Phase 4｜手寫 MaxHeap Top-K 排名 + LCS 相關詞推薦 + 整理回傳結果
        // ====================================================================
        long tPhase4Start = System.nanoTime();
        List<WebTree> rankedTrees = phase4RankingService.rank(new ArrayList<>(treesByUrl.values()), topK);
        List<String> relatedKeywords = phase4KeywordDeriver.derive(rankedTrees, aiResult.rawQuery());
        long endAll = System.nanoTime();

        List<SearchResponse.RankedSiteResult> results = buildResultList(rankedTrees);

        SearchResponse.AiPreprocessSummary aiSummary = new SearchResponse.AiPreprocessSummary(
                aiResult.detectedLanguage().label(),
                aiResult.rawQuery(),
                finalUsedQuery,
                aiResult.terms(),
                aiResult.overallIs3c(),
                aiResult.lcsScore(),
                aiResult.retryCount(),
                aiResult.elapsedMs(),
                aiResult.status(),
                aiResult.model(),
                aiResult.errorDetail()
        );

        SearchResponse.DebugTrace debugTrace = new SearchResponse.DebugTrace(
                toMs(endAll - startAll),
                toMs(afterPhase1 - startAll),
                toMs(phase2SearchNanos),
                toMs(phase3ScoringNanos),
                toMs(endAll - tPhase4Start),
                allCandidates.size(),
                keywords.size(),
                List.copyOf(queryTermSet),
                degradationSteps,
                allCandidates
        );

        return new SearchResponse(
                aiResult.rawQuery(),
                phase2SearchService.providerName(),
                relatedKeywords,
                results,
                null,
                aiSummary,
                debugTrace
        );
    }

    /** 【Phase 2 規劃】3C 查詢直接搜；非 3C 查詢準備「手機 → 3C → 科技 → 非科技」4 層 */
    private List<TierQuery> buildTierPlan(QueryPreprocessResult aiResult) {
        String joined = String.join(" ", aiResult.termStrings()).trim();
        if (joined.isEmpty()) joined = aiResult.rawQuery();

        if (aiResult.overallIs3c()) {
            return List.of(new TierQuery("DIRECT_3C", joined));
        }

        // 如果 AI 找到 3C 撞名焦點（例如「馬里亞納」），前 3 層先用焦點詞去搜
        String target = (aiResult.focusTerm() != null && !aiResult.focusTerm().isBlank())
                ? aiResult.focusTerm()
                : joined;

        List<TierQuery> plan = new ArrayList<>();
        for (String prefix : keywordCatalog.getDegradationPrefixes(aiResult.detectedLanguage())) {
            plan.add(new TierQuery(prefix, prefix + " " + target));
        }
        plan.add(new TierQuery("非科技", aiResult.rawQuery()));
        return plan;
    }

    /** 【Phase 3 批次平行計分】把這一批網站同時交給 Virtual Threads 去爬樹與計分 */
    private void runPhase3ScoringBatch(
            List<TaggedCandidate> batch,
            List<KeywordDefinition> keywords,
            Set<String> queryTermSet,
            Set<String> topicCapTerms,
            Set<String> blockedHosts,
            Map<String, WebTree> treesByUrl
    ) {
        if (batch.isEmpty()) return;

        List<CompletableFuture<ScoredCandidate>> futures = new ArrayList<>();
        for (TaggedCandidate item : batch) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                WebTree tree = phase3SiteScoringService.buildAndScoreSite(
                        item.candidate(), keywords, queryTermSet, topicCapTerms, blockedHosts
                );
                tree.setSourceTier(item.tierName());
                return new ScoredCandidate(normalizeUrl(item.candidate().url()), tree);
            }, executor));
        }

        for (CompletableFuture<ScoredCandidate> f : futures) {
            ScoredCandidate done = f.join();
            treesByUrl.put(done.urlKey(), done.tree());
        }
    }

    /** 數看看目前有幾個網頁達到「硬體 3C」標準（純硬體分 >= 15 且命中 >= 3 種硬體詞） */
    private int count3cHits(Iterable<WebTree> trees) {
        int hits = 0;
        for (WebTree t : trees) {
            if (t == null) continue;
            WebPageResult root = t.getRoot().getPage();
            if (root.hardware3cScore() >= properties.min3cScore() && root.hardware3cDistinctCount() >= 3) {
                hits++;
            }
        }
        return hits;
    }

    /** 把排完名的 WebTree 轉成前端 JSON 格式 */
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

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    private record TierQuery(String tierName, String query) {}
    private record TaggedCandidate(String tierName, SearchCandidate candidate) {}
    private record ScoredCandidate(String urlKey, WebTree tree) {}
}
