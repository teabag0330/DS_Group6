package com.example.search.model;

/**
 * 【Phase 3 核心資料結構節點】單一關鍵字在某網頁的計分與定義資料。
 */
public class Keyword {
    /** 從 keywords.json 載入的關鍵字設定（名稱、分類、權重、英文單字邊界） */
    public record Definition(String category, String name, double weight, boolean wordBoundary) {}

    /** 計分完成後回傳給前端 JSON 的命中明細 */
    public record Match(String name, int count, int effectiveCount, int titleCount, double weight, double score) {}

    private final String name;
    private final int rawCount;
    private final int count;
    private final int titleCount;
    private final double weight;
    private final double score;

    public Keyword(String name, int rawCount, int count, int titleCount, double weight, double score) {
        this.name = name;
        this.rawCount = rawCount;
        this.count = count;
        this.titleCount = titleCount;
        this.weight = weight;
        this.score = score;
    }

    public Keyword(String name, int count, double weight) {
        this(name, count, count, 0, weight, count * weight);
    }

    public String getName() { return name; }
    public int getRawCount() { return rawCount; }
    public int getCount() { return count; }
    public int getTitleCount() { return titleCount; }
    public double getWeight() { return weight; }
    public double getScore() { return score; }

    public Match toMatch() {
        return new Match(name, rawCount, count, titleCount, weight, score);
    }

    @Override
    public String toString() {
        return "[" + name + "," + count + "," + weight + "]";
    }
}
