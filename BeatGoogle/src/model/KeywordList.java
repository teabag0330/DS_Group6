package model;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 07 KeywordList ｜ 自製單向 Linked List
 * 依 count 遞增，再依 weight 遞增；兩者相同時維持插入順序。
 *
 * 錯誤回報沿用 HW4 規則：
 *   - output 類方法：索引越界 / n 超過 size 回傳 "InvalidOperation"，找不到回傳 "NotFound"
 *   - delete 類方法：索引越界 / n 超過 size 時輸出 "InvalidOperation"，串列不變
 */
public class KeywordList {

    public static final String INVALID = "InvalidOperation";
    public static final String NOT_FOUND = "NotFound";

    private KeywordNode head;
    private int size;

    public KeywordList() {
        head = null;
        size = 0;
    }

    public int size() { return size; }
    public boolean isEmpty() { return size == 0; }
    public KeywordNode getHead() { return head; }

    // ---------------- 新增 ----------------

    /** 依 count、weight 找位置插入；排序鍵完全相同時放在既有元素之後（保留插入先後） */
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

    /** a 是否必須排在 b 前面（嚴格小於，相等時回傳 false 以保持穩定） */
    private static boolean comesBefore(Keyword a, Keyword b) {
        if (a.getCount() != b.getCount()) return a.getCount() < b.getCount();
        return a.getWeight() < b.getWeight();
    }

    // ---------------- 輸出 ----------------

    /** 索引 i（從 0 開始）的關鍵字文字 */
    public String outputIndex(int i) {
        if (i < 0 || i >= size) return INVALID;
        return nodeAt(i).data.toString();
    }

    /** 所有 count 等於 c 的 Keyword */
    public String outputCount(int c) {
        return collect(k -> k.getCount() == c);
    }

    /** 所有名稱包含子字串 s 的 Keyword */
    public String outputHas(String s) {
        return collect(k -> k.getName().contains(s));
    }

    /** 所有名稱完全等於 s 的 Keyword */
    public String outputName(String s) {
        return collect(k -> k.getName().equals(s));
    }

    /** 前 n 個元素 */
    public String outputFirstN(int n) {
        if (n < 0 || n > size) return INVALID;
        StringBuilder sb = new StringBuilder();
        KeywordNode cur = head;
        for (int i = 0; i < n; i++, cur = cur.next) {
            if (i > 0) sb.append(' ');
            sb.append(cur.data);
        }
        return sb.toString();
    }

    /** Σ(keyword.count × keyword.weight) */
    public double outputScore() {
        double total = 0;
        for (KeywordNode cur = head; cur != null; cur = cur.next) {
            total += cur.data.getScore();
        }
        return total;
    }

    // ---------------- 刪除 ----------------

    /** 刪除索引 i 的節點並重接 next */
    public void deleteIndex(int i) {
        if (i < 0 || i >= size) {
            System.out.println(INVALID);
            return;
        }
        if (i == 0) {
            head = head.next;
        } else {
            KeywordNode prev = nodeAt(i - 1);
            prev.next = prev.next.next;
        }
        size--;
    }

    public void deleteCount(int c) {
        deleteIf(k -> k.getCount() == c);
    }

    public void deleteHas(String s) {
        deleteIf(k -> k.getName().contains(s));
    }

    public void deleteName(String s) {
        deleteIf(k -> k.getName().equals(s));
    }

    /** 刪除前 n 個節點 */
    public void deleteFirstN(int n) {
        if (n < 0 || n > size) {
            System.out.println(INVALID);
            return;
        }
        for (int i = 0; i < n; i++) {
            head = head.next;
        }
        size -= n;
    }

    // ---------------- 其他 ----------------

    /** 依串列順序轉成 List（給 JSON 輸出等用途，不影響串列本身） */
    public List<Keyword> toList() {
        List<Keyword> list = new ArrayList<>(size);
        for (KeywordNode cur = head; cur != null; cur = cur.next) {
            list.add(cur.data);
        }
        return list;
    }

    @Override
    public String toString() {
        return outputFirstN(size);
    }

    private KeywordNode nodeAt(int i) {
        KeywordNode cur = head;
        for (int j = 0; j < i; j++) cur = cur.next;
        return cur;
    }

    private String collect(Predicate<Keyword> match) {
        StringBuilder sb = new StringBuilder();
        for (KeywordNode cur = head; cur != null; cur = cur.next) {
            if (match.test(cur.data)) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(cur.data);
            }
        }
        return sb.length() == 0 ? NOT_FOUND : sb.toString();
    }

    private void deleteIf(Predicate<Keyword> match) {
        // 先移除開頭連續符合的節點
        while (head != null && match.test(head.data)) {
            head = head.next;
            size--;
        }
        if (head == null) return;
        KeywordNode prev = head;
        while (prev.next != null) {
            if (match.test(prev.next.data)) {
                prev.next = prev.next.next;
                size--;
            } else {
                prev = prev.next;
            }
        }
    }
}
