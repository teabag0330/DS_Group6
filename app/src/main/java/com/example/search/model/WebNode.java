package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Node in a multi-layer {@link WebTree}.
 */
public class WebNode {
    private WebNode parent;
    private final List<WebNode> children = new ArrayList<>();
    private final WebPageResult page;
    private int depth;
    private double nodeScore;
    private double decayedContribution;

    public WebNode(WebPageResult page) {
        this.page = page;
        this.depth = page.depth();
        this.nodeScore = page.pageScore();
        this.decayedContribution = page.pageScore();
    }

    public void addChild(WebNode child) {
        child.parent = this;
        child.depth = this.depth + 1;
        children.add(child);
    }

    public WebNode getParent() {
        return parent;
    }

    public List<WebNode> getChildren() {
        return children;
    }

    public WebPageResult getPage() {
        return page;
    }

    public int getDepth() {
        return depth;
    }

    public double getNodeScore() {
        return nodeScore;
    }

    public void setNodeScore(double nodeScore) {
        this.nodeScore = nodeScore;
    }

    public double getDecayedContribution() {
        return decayedContribution;
    }

    public void setDecayedContribution(double decayedContribution) {
        this.decayedContribution = decayedContribution;
    }
}
