package com.example.search;

import com.example.search.model.Keyword;
import com.example.search.model.KeywordList;
import com.example.search.model.MaxHeap;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import com.example.search.service.RankingService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebTreeAndRankingTest {

    @Test
    void postOrderAggregatesChildScoresAndMaxHeapRanksTopK() {
        WebNode rootA = new WebNode(new WebPageResult("https://a.com", "A", "", "", List.of(), 20.0));
        rootA.addChild(new WebNode(new WebPageResult("https://a.com/1", "A1", "", "", List.of(), 35.0)));
        WebTree treeA = new WebTree(rootA);
        treeA.setSearchRank(2);
        assertThat(treeA.calculatePostOrderScore()).isEqualTo(55.0);

        WebNode rootB = new WebNode(new WebPageResult("https://b.com", "B", "", "", List.of(), 80.0));
        WebTree treeB = new WebTree(rootB);
        treeB.setSearchRank(1);
        treeB.calculatePostOrderScore();

        WebNode rootC = new WebNode(new WebPageResult("https://c.com", "C", "", "", List.of(), -5.0));
        WebTree treeC = new WebTree(rootC);
        treeC.setSearchRank(3);
        treeC.calculatePostOrderScore();

        RankingService rankingService = new RankingService();
        List<WebTree> top2 = rankingService.rank(List.of(treeC, treeA, treeB), 2);
        assertThat(top2).hasSize(2);
        assertThat(top2.get(0).getTotalScore()).isEqualTo(80.0);
        assertThat(top2.get(1).getTotalScore()).isEqualTo(55.0);
    }

    @Test
    void keywordListSortsByAbsScoreAndMaxHeapBreaksTiesBySearchRank() {
        KeywordList list = new KeywordList();
        list.add(new Keyword("GB", 1, 2.0));
        list.add(new Keyword("散熱", 3, 5.0));
        list.add(new Keyword("點此購買", 2, -4.0));
        assertThat(list.outputScore()).isEqualTo(9.0);
        assertThat(list.toMatchList()).extracting(m -> m.name()).containsExactly("散熱", "點此購買", "GB");

        WebTree tieLater = new WebTree(new WebNode(new WebPageResult("https://late.test", "Late", "", "", List.of(), 30.0)));
        tieLater.setSearchRank(5);
        tieLater.calculatePostOrderScore();

        WebTree tieEarlier = new WebTree(new WebNode(new WebPageResult("https://early.test", "Early", "", "", List.of(), 30.0)));
        tieEarlier.setSearchRank(1);
        tieEarlier.calculatePostOrderScore();

        MaxHeap heap = new MaxHeap(List.of(tieLater, tieEarlier));
        assertThat(heap.extractMax()).isSameAs(tieEarlier);
        assertThat(heap.extractMax()).isSameAs(tieLater);
    }
}
