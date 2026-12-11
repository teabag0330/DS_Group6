package com.example.search.model;

/**
 * 08 KeywordNode ｜ Linked List 節點
 */
public class KeywordNode {
    Keyword data;
    KeywordNode next;

    public KeywordNode(Keyword data) {
        this.data = data;
    }

    public Keyword getData() {
        return data;
    }

    public KeywordNode getNext() {
        return next;
    }
}
