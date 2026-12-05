package model;

import java.util.List;

/**
 * WebTree ｜ 網站樹
 * 管理由 WebNode 組成的樹：後序走訪計算所有 nodeScore，再以前序方式輸出樹的層次。
 */
public class WebTree {

    private final WebNode root;

    public WebTree(WebNode root) {
        this.root = root;
    }

    public WebTree(WebPage rootPage) {
        this(new WebNode(rootPage));
    }

    public WebNode getRoot() {
        return root;
    }

    /** 從 root 開始後序走訪，為各節點計算自身分數與子樹累積分數 */
    public void calculateScores(List<Keyword> keys) {
        if (root != null) postOrder(root, keys);
    }

    /** 由 root 開始，用 preorder 輸出樹狀內容 */
    public void printTree() {
        System.out.print(toTreeString());
    }

    /** printTree() 的內容（方便測試或回傳給前端） */
    public String toTreeString() {
        StringBuilder sb = new StringBuilder();
        if (root != null) preOrder(root, 0, sb);
        return sb.toString();
    }

    /** 先處理所有 child，再計分自身，回傳 nodeScore */
    private double postOrder(WebNode node, List<Keyword> keys) {
        double childSum = 0;
        for (WebNode child : node.children) {
            childSum += postOrder(child, keys);
        }
        node.webPage.calculateScore(keys);
        node.nodeScore = node.webPage.getScore() + childSum;
        return node.nodeScore;
    }

    /** 先輸出當前節點，再依 depth 縮排處理子節點 */
    private void preOrder(WebNode node, int depth, StringBuilder sb) {
        sb.append("\t".repeat(depth))
                .append('(').append(node.webPage.getName()).append(',').append(node.nodeScore).append(')')
                .append('\n');
        for (WebNode child : node.children) {
            preOrder(child, depth + 1, sb);
        }
    }
}
