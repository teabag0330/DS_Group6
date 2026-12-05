package service;

import java.util.ArrayList;
import java.util.List;
import model.MaxHeap;
import model.WebPage;

/**
 * 09 RankingService ｜ Top-K 排名
 * 接收已計算 score 的 WebPage 清單，用 MaxHeap 取出分數最高的前 K 個網頁。
 */
public class RankingService {

    /** new MaxHeap(pages)，執行最多 K 次 extractMax()，回傳由高分到低分的清單 */
    public List<WebPage> rank(List<WebPage> pages, int topK) {
        MaxHeap heap = new MaxHeap(pages);
        List<WebPage> result = new ArrayList<>();
        while (result.size() < topK && !heap.isEmpty()) {
            result.add(heap.extractMax());
        }
        return result;
    }
}
