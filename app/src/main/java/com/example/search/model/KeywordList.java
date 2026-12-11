package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 【Phase 3 核心資料結構】自製單向 Linked List（KeywordList）
 * 依絕對影響分數 |score| 由大到小插入排序，並走訪加總整頁分數 outputScore()。
 */
public class KeywordList {
    private KeywordNode head;
    private int size;

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public KeywordNode getHead() {
        return head;
    }

    /** 依 |score| 由大到小、同分依 rawCount 由大到小插入 Linked List */
    public void add(Keyword k) {
        KeywordNode node = new KeywordNode(k);
        if (head == null || comesBefore(k, head.data)) {
            node.next = head;
            head = node;
        } else {
            KeywordNode cur = head;
            while (cur.next != null && !comesBefore(k, cur.next.data)) {
                cur = cur.next;
            }
            node.next = cur.next;
            cur.next = node;
        }
        size++;
    }

    private static boolean comesBefore(Keyword a, Keyword b) {
        int cmp = Double.compare(Math.abs(a.getScore()), Math.abs(b.getScore()));
        if (cmp != 0) return cmp > 0;
        return a.getRawCount() > b.getRawCount();
    }

    /** 走訪單向 Linked List 加總 Σ(keyword score) */
    public double outputScore() {
        double total = 0.0;
        for (KeywordNode cur = head; cur != null; cur = cur.next) {
            total += cur.data.getScore();
        }
        return total;
    }

    /** 轉成 KeywordMatch 清單給 JSON 回傳與前端顯示 */
    public List<KeywordMatch> toMatchList() {
        List<KeywordMatch> list = new ArrayList<>(size);
        for (KeywordNode cur = head; cur != null; cur = cur.next) {
            list.add(cur.data.toMatch());
        }
        return list;
    }
}
