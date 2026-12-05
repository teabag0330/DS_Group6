package model;

import java.util.ArrayList;
import java.util.List;

/**
 * WebNode ｜ 樹節點
 * 把 WebPage 放進樹狀結構，保留父節點、子節點，以及整棵子樹的累積得分。
 */
public class WebNode {

    WebNode parent;
    final List<WebNode> children = new ArrayList<>();
    final WebPage webPage;
    double nodeScore;

    public WebNode(WebPage webPage) {
        this.webPage = webPage;
    }

    /** 加入子節點，並同步設定 child.parent = this */
    public void addChild(WebNode child) {
        children.add(child);
        child.parent = this;
    }

    public WebNode getParent() { return parent; }
    public List<WebNode> getChildren() { return children; }
    public WebPage getWebPage() { return webPage; }
    public double getNodeScore() { return nodeScore; }
}
