package model;

import java.util.ArrayList;
import java.util.List;

/**
 * 10 MaxHeap ｜ 最大堆積
 * 自行實作的 Max-Heap，用陣列表示完全二元樹；分數最高的 WebPage 在根節點。
 * 父節點 i 的子節點為 2i+1、2i+2；子節點 i 的父節點為 (i-1)/2。
 * 分數相同時，原搜尋名次較前（searchRank 較小）者視為較大，讓結果穩定。
 */
public class MaxHeap {

    private final ArrayList<WebPage> heap;

    /** 建構空 Heap */
    public MaxHeap() {
        heap = new ArrayList<>();
    }

    /** 複製候選網頁，從最後一個內部節點往前 heapifyDown，O(n) 建 Heap */
    public MaxHeap(List<WebPage> pages) {
        heap = new ArrayList<>(pages);
        for (int i = heap.size() / 2 - 1; i >= 0; i--) {
            heapifyDown(i);
        }
    }

    /** 插入最後面並 heapifyUp；O(log n) */
    public void insert(WebPage page) {
        heap.add(page);
        heapifyUp(heap.size() - 1);
    }

    /** 取走根節點（最高分），最後一個補到根後 heapifyDown；O(log n)。空 Heap 回傳 null */
    public WebPage extractMax() {
        if (heap.isEmpty()) return null;
        WebPage max = heap.get(0);
        WebPage last = heap.remove(heap.size() - 1);
        if (!heap.isEmpty()) {
            heap.set(0, last);
            heapifyDown(0);
        }
        return max;
    }

    /** 查看根節點但不刪除；O(1)。空 Heap 回傳 null */
    public WebPage peek() {
        return heap.isEmpty() ? null : heap.get(0);
    }

    public boolean isEmpty() {
        return heap.isEmpty();
    }

    public int size() {
        return heap.size();
    }

    /** 與父節點比較，必要時向上交換直到父 ≥ 子 */
    private void heapifyUp(int index) {
        while (index > 0) {
            int parent = (index - 1) / 2;
            if (!greater(heap.get(index), heap.get(parent))) break;
            swap(index, parent);
            index = parent;
        }
    }

    /** 與較大的子節點交換，直到父 ≥ 子 */
    private void heapifyDown(int index) {
        int n = heap.size();
        while (true) {
            int left = 2 * index + 1;
            int right = left + 1;
            int largest = index;
            if (left < n && greater(heap.get(left), heap.get(largest))) largest = left;
            if (right < n && greater(heap.get(right), heap.get(largest))) largest = right;
            if (largest == index) return;
            swap(index, largest);
            index = largest;
        }
    }

    private void swap(int i, int j) {
        WebPage tmp = heap.get(i);
        heap.set(i, heap.get(j));
        heap.set(j, tmp);
    }

    /** a 是否應排在 b 前面 */
    private static boolean greater(WebPage a, WebPage b) {
        int cmp = Double.compare(a.getTotalScore(), b.getTotalScore()); // 總分：本頁 + 子網頁加權
        if (cmp != 0) return cmp > 0;
        return a.getSearchRank() < b.getSearchRank();
    }
}
