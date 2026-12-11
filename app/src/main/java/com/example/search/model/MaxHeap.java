package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 【Phase 4 核心資料結構】自製陣列式完全二元最大堆積（MaxHeap）
 * 分數最高的 WebTree 在根節點；同分時原搜尋名次（searchRank）較前者優先。
 */
public class MaxHeap {
    private final ArrayList<WebTree> heap;

    public MaxHeap() {
        this.heap = new ArrayList<>();
    }

    /** 由既有的 WebTree 清單以 O(n) 自底向上建堆 */
    public MaxHeap(List<WebTree> trees) {
        this.heap = trees == null ? new ArrayList<>() : new ArrayList<>(trees);
        for (int i = heap.size() / 2 - 1; i >= 0; i--) {
            heapifyDown(i);
        }
    }

    public void insert(WebTree tree) {
        heap.add(tree);
        heapifyUp(heap.size() - 1);
    }

    /** 取出根節點（最高分 WebTree），O(log n) */
    public WebTree extractMax() {
        if (heap.isEmpty()) return null;
        WebTree max = heap.get(0);
        WebTree last = heap.remove(heap.size() - 1);
        if (!heap.isEmpty()) {
            heap.set(0, last);
            heapifyDown(0);
        }
        return max;
    }

    public WebTree peek() {
        return heap.isEmpty() ? null : heap.get(0);
    }

    public boolean isEmpty() {
        return heap.isEmpty();
    }

    public int size() {
        return heap.size();
    }

    private void heapifyUp(int index) {
        while (index > 0) {
            int parent = (index - 1) / 2;
            if (!greater(heap.get(index), heap.get(parent))) break;
            swap(index, parent);
            index = parent;
        }
    }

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
        WebTree tmp = heap.get(i);
        heap.set(i, heap.get(j));
        heap.set(j, tmp);
    }

    private static boolean greater(WebTree a, WebTree b) {
        int cmp = Double.compare(a.getFinalScore(), b.getFinalScore());
        if (cmp != 0) return cmp > 0;
        int rankA = a.getSearchRank() > 0 ? a.getSearchRank() : Integer.MAX_VALUE;
        int rankB = b.getSearchRank() > 0 ? b.getSearchRank() : Integer.MAX_VALUE;
        return rankA < rankB;
    }
}
