package com.example.search.service;

import com.example.search.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Extracts Top-K ranked {@link WebTree} sites using Java's built-in {@link PriorityQueue} as a max-heap.
 */
@Service
public class RankingService {

    public List<WebTree> rank(List<WebTree> trees, int topK) {
        if (trees == null || trees.isEmpty() || topK <= 0) {
            return List.of();
        }
        PriorityQueue<WebTree> maxHeap = new PriorityQueue<>(
                trees.size(),
                Comparator.comparingDouble(WebTree::getTotalScore).reversed()
        );
        maxHeap.addAll(trees);

        List<WebTree> ranked = new ArrayList<>(Math.min(topK, trees.size()));
        for (int i = 0; i < topK && !maxHeap.isEmpty(); i++) {
            ranked.add(maxHeap.poll());
        }
        return ranked;
    }
}
