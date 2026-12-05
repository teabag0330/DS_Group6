package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 2 site tree: root page + same-domain child pages with post-order score aggregation.
 */
public class WebTree {
    private final WebNode root;

    public WebTree(WebNode root) {
        this.root = root;
    }

    public WebNode getRoot() {
        return root;
    }

    /**
     * Post-order traversal: accumulates children scores into each parent's nodeScore.
     */
    public double calculatePostOrderScore() {
        return computePostOrder(root);
    }

    private double computePostOrder(WebNode node) {
        if (node == null) {
            return 0.0;
        }
        double total = node.getPage().pageScore();
        for (WebNode child : node.getChildren()) {
            total += computePostOrder(child);
        }
        node.setNodeScore(total);
        return total;
    }

    public double getTotalScore() {
        return root == null ? 0.0 : root.getNodeScore();
    }

    /**
     * Pre-order traversal collecting all plain texts in this site tree for Stage 4 keyword derivation.
     */
    public String collectAllPlainText() {
        StringBuilder sb = new StringBuilder();
        appendPreOrderText(root, sb);
        return sb.toString();
    }

    private void appendPreOrderText(WebNode node, StringBuilder sb) {
        if (node == null) return;
        if (!node.getPage().plainText().isBlank()) {
            sb.append(node.getPage().plainText()).append(' ');
        }
        for (WebNode child : node.getChildren()) {
            appendPreOrderText(child, sb);
        }
    }

    public List<WebPageResult> getChildPages() {
        List<WebPageResult> list = new ArrayList<>();
        if (root != null) {
            for (WebNode child : root.getChildren()) {
                list.add(child.getPage());
            }
        }
        return list;
    }
}
