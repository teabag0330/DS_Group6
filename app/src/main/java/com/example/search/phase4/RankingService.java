package com.example.search.phase4;

import com.example.search.model.MaxHeap;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * ============================================================================
 * 【Phase 4】Top-K 排名服務（使用手寫 MaxHeap）
 * ============================================================================
 * 流程非常單純：
 *   1. 把每棵 WebTree 的後序總分記到 finalScore，並整理成前端 Debug 要看的 ScoreBreakdown。
 *   2. 全部丟進課堂手寫的 MaxHeap（最大堆積）。
 *   3. 連續呼叫 extractMax() K 次，就能拿到分數最高的前 K 個網站（同分時原搜尋名次較前者優先）。
 */
@Service
public class RankingService {

    public List<WebTree> rank(List<WebTree> trees, int topK) {
        if (trees == null || trees.isEmpty() || topK <= 0) {
            return List.of();
        }

        // Step 4.1：把每棵樹的總分與拆解資訊填好
        for (WebTree tree : trees) {
            double treeScore = tree.getTotalScore();
            WebPageResult root = tree.getRoot().getPage();
            tree.setFinalScore(treeScore);
            tree.setScoreBreakdown(new WebTree.ScoreBreakdown(
                    treeScore,
                    root.hardware3cScore(),
                    root.marketingDiscount(),
                    root.negativeDistinctCount(),
                    tree.anyQueryCapTriggered(),
                    tree.anyPositiveCapTriggered(),
                    tree.getSourceTier()
            ));
        }

        // Step 4.2：用 MaxHeap 取出前 K 名
        MaxHeap maxHeap = new MaxHeap(trees);
        List<WebTree> ranked = new ArrayList<>();
        for (int i = 0; i < topK && !maxHeap.isEmpty(); i++) {
            ranked.add(maxHeap.extractMax());
        }
        return ranked;
    }
}
