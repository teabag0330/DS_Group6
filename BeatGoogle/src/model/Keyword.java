package model;

/**
 * 06 Keyword ｜ 關鍵字資料
 * 三元組 [name, count, weight]：在某個網頁內，某關鍵字出現的次數及權重。
 */
public class Keyword {

    private final String name;
    private final int count;
    private final double weight;

    public Keyword(String name, int count, double weight) {
        this.name = name;
        this.count = count;
        this.weight = weight;
    }

    /** 使用者設定用：只有名稱與權重，count 為 0 */
    public Keyword(String name, double weight) {
        this(name, 0, weight);
    }

    /** count × weight：此關鍵字對網頁的分數貢獻 */
    public double getScore() {
        return count * weight;
    }

    public String getName() { return name; }
    public int getCount() { return count; }
    public double getWeight() { return weight; }

    /** HW4 格式：[name,count,weight] */
    @Override
    public String toString() {
        return "[" + name + "," + count + "," + weight + "]";
    }
}
