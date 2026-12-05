package com.example.search.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Node in a Stage 2 {@link WebTree}.
 */
public class WebNode {
    private WebNode parent;
    private final List<WebNode> children = new ArrayList<>();
    private final WebPageResult page;
    private double nodeScore;

    public WebNode(WebPageResult page) {
        this.page = page;
        this.nodeScore = page.pageScore();
    }

    public void addChild(WebNode child) {
        child.parent = this;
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

    public double getNodeScore() {
        return nodeScore;
    }

    public void setNodeScore(double nodeScore) {
        this.nodeScore = nodeScore;
    }
}
