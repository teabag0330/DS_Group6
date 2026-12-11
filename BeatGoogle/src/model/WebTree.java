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
        double[] ones = new double[64];
        java.util.Arrays.fill(ones, 1);
        calculateScores(keys, List.of(), ones);
    }

    /**
     * 同上，但各層分數乘上 levelWeights（以根網頁為準，例如 [1, 1/100, 1/1000]：
     * 根網頁總分 = 本頁 + 子網頁 × 1/100 + 孫網頁 × 1/1000）。
     * 每個節點的 nodeScore = 本頁 + Σ 子節點 nodeScore × (下一層權重 / 這一層權重)。
     * 每頁計分時 queryTerms（使用者搜尋字詞）受 5 : 1 上限限制。超過權重陣列的層數以 0 計。
     */
    public void calculateScores(List<Keyword> keys, List<String> queryTerms, double[] levelWeights) {
        calculateScores(keys, queryTerms, List.of(), levelWeights);
    }

    /** 同上，topicTerms（主題詞）受 1 : 5 上限限制 */
    public void calculateScores(List<Keyword> keys, List<String> queryTerms, List<String> topicTerms, double[] levelWeights) {
        if (root != null) postOrder(root, 0, keys, queryTerms, topicTerms, levelWeights);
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

    /** 先處理所有 child，再計分自身：nodeScore = 本頁分數 + (下一層權重 / 這一層權重) × Σ 子節點 nodeScore */
    private double postOrder(WebNode node, int depth, List<Keyword> keys, List<String> queryTerms,
                             List<String> topicTerms, double[] w) {
        double childSum = 0;
        for (WebNode child : node.children) {
            childSum += postOrder(child, depth + 1, keys, queryTerms, topicTerms, w);
        }
        node.webPage.calculateScore(keys, queryTerms, topicTerms);
        double here = depth < w.length ? w[depth] : 0;
        double next = depth + 1 < w.length ? w[depth + 1] : 0;
        node.nodeScore = node.webPage.getScore() + (here == 0 ? 0 : next / here) * childSum;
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
