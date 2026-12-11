package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-layer site tree (Root depth 0 + up to 3 layers of same-domain subpages)
 * with depth-decayed post-order score aggregation.
 */
public class WebTree {
    public record ScoreBreakdown(
            double treeScore,
            double default3cScore,
            double finalScore,
            boolean queryCapTriggered,
            boolean scoreCapTriggered,
            String sourceTier,
            String publishedDate
    ) {}

    private final WebNode root;
    private int searchRank;
    private String sourceTier = "DIRECT_3C";
    private String publishedDate;
    private double finalScore;
    private ScoreBreakdown scoreBreakdown;

    public WebTree(WebNode root) {
        this.root = root;
        this.finalScore = root == null ? 0.0 : root.getNodeScore();
    }

    public WebNode getRoot() { return root; }
    public int getSearchRank() { return searchRank; }
    public void setSearchRank(int searchRank) { this.searchRank = searchRank; }
    public String getSourceTier() { return sourceTier; }
    public void setSourceTier(String sourceTier) { this.sourceTier = sourceTier; }
    public String getPublishedDate() { return publishedDate; }
    public void setPublishedDate(String publishedDate) { this.publishedDate = publishedDate; }
    public double getFinalScore() { return finalScore; }
    public void setFinalScore(double finalScore) { this.finalScore = finalScore; }
    public ScoreBreakdown getScoreBreakdown() { return scoreBreakdown; }
    public void setScoreBreakdown(ScoreBreakdown scoreBreakdown) { this.scoreBreakdown = scoreBreakdown; }

    public double calculatePostOrderScore() {
        return calculatePostOrderScore(1.0);
    }

    /**
     * Post-order traversal: applies depthDecay^depth to each node's pageScore
     * and accumulates children scores into each parent's nodeScore.
     */
    public double calculatePostOrderScore(double depthDecay) {
        double decay = (depthDecay <= 0 || depthDecay > 1.0) ? 1.0 : depthDecay;
        double total = computePostOrder(root, decay);
        if (scoreBreakdown == null) {
            this.finalScore = total;
        }
        return total;
    }

    private double computePostOrder(WebNode node, double depthDecay) {
        if (node == null) return 0.0;
        double contribution = node.getPage().pageScore() * Math.pow(depthDecay, node.getDepth());
        node.setDecayedContribution(contribution);
        double total = contribution;
        for (WebNode child : node.getChildren()) {
            total += computePostOrder(child, depthDecay);
        }
        node.setNodeScore(total);
        return total;
    }

    public double getTotalScore() {
        return root == null ? 0.0 : root.getNodeScore();
    }

    /** Sum of default 3C positive keyword scores across root and subpages (without depth decay bias). */
    public double getTotalDefault3cScore() {
        return sumDefault3c(root);
    }

    private double sumDefault3c(WebNode node) {
        if (node == null) return 0.0;
        double sum = node.getPage().default3cScore();
        for (WebNode child : node.getChildren()) {
            sum += sumDefault3c(child);
        }
        return sum;
    }

    /** Pre-order traversal collecting all plain texts in this site tree for related keyword derivation. */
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

    /** Returns all descendant subpage nodes (depth >= 1) in pre-order. */
    public List<WebNode> getAllSubpageNodes() {
        List<WebNode> list = new ArrayList<>();
        if (root != null) {
            for (WebNode child : root.getChildren()) {
                collectSubnodes(child, list);
            }
        }
        return list;
    }

    private void collectSubnodes(WebNode node, List<WebNode> acc) {
        acc.add(node);
        for (WebNode child : node.getChildren()) {
            collectSubnodes(child, acc);
        }
    }

    public boolean anyQueryCapTriggered() {
        return checkFlag(root, true);
    }

    public boolean anyScoreCapTriggered() {
        return checkFlag(root, false);
    }

    private boolean checkFlag(WebNode node, boolean queryCap) {
        if (node == null) return false;
        if (queryCap ? node.getPage().queryCapTriggered() : node.getPage().scoreCapTriggered()) {
            return true;
        }
        for (WebNode child : node.getChildren()) {
            if (checkFlag(child, queryCap)) return true;
        }
        return false;
    }
}
