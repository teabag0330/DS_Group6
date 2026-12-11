package com.example.search.model;

/**
 * 06 Keyword ｜ 關鍵字資料
 * 記錄單一關鍵字在某網頁的出現次數、標題命中次數、權重與得分。
 */
public class Keyword {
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

    public KeywordMatch toMatch() {
        return new KeywordMatch(name, rawCount, count, titleCount, weight, score);
    }

    @Override
    public String toString() {
        return "[" + name + "," + count + "," + weight + "]";
    }
}
