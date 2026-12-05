package model;

/**
 * 08 KeywordNode ｜ Linked List 節點
 * 存一筆 Keyword，並記住下一個節點的位置。
 */
public class KeywordNode {

    Keyword data;
    KeywordNode next;

    public KeywordNode(Keyword k) {
        this.data = k;
        this.next = null;
    }

    public Keyword getData() { return data; }
    public KeywordNode getNext() { return next; }
}
