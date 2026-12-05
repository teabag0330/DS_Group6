package com.example.search;

import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.service.RankingService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebTreeAndRankingTest {

    @Test
    void postOrderAggregatesChildScoresAndPriorityQueueRanksTopK() {
        WebNode rootA = new WebNode(new WebPageResult("https://a.com", "A", "", "", List.of(), 20.0));
        rootA.addChild(new WebNode(new WebPageResult("https://a.com/1", "A1", "", "", List.of(), 35.0)));
        WebTree treeA = new WebTree(rootA);
        assertThat(treeA.calculatePostOrderScore()).isEqualTo(55.0);

        WebNode rootB = new WebNode(new WebPageResult("https://b.com", "B", "", "", List.of(), 80.0));
        WebTree treeB = new WebTree(rootB);
        treeB.calculatePostOrderScore();

        WebNode rootC = new WebNode(new WebPageResult("https://c.com", "C", "", "", List.of(), -5.0));
        WebTree treeC = new WebTree(rootC);
        treeC.calculatePostOrderScore();

        RankingService rankingService = new RankingService();
        List<WebTree> top2 = rankingService.rank(List.of(treeC, treeA, treeB), 2);
        assertThat(top2).hasSize(2);
        assertThat(top2.get(0).getTotalScore()).isEqualTo(80.0);
        assertThat(top2.get(1).getTotalScore()).isEqualTo(55.0);
    }
}
