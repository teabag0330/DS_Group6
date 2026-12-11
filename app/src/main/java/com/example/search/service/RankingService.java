package com.example.search.service;

import com.example.search.model.MaxHeap;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 09 RankingService ｜ Top-K 排名
 * 直接以 WebTree 後序深度衰減總分，交由自製 MaxHeap 取出前 K 名（同分依原 searchRank 排序）。
 */
@Service
public class RankingService {

    public List<WebTree> rank(List<WebTree> trees, int topK) {
        if (trees == null || trees.isEmpty() || topK <= 0) {
            return List.of();
        }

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

        MaxHeap maxHeap = new MaxHeap(trees);
        List<WebTree> ranked = new ArrayList<>(Math.min(topK, trees.size()));
        for (int i = 0; i < topK && !maxHeap.isEmpty(); i++) {
            ranked.add(maxHeap.extractMax());
        }
        return ranked;
    }
}
