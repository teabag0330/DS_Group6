package util;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.file.Path;

/**
 * 使用者搜尋字詞的語言：繁體中文、簡體中文、英文，各自對應一個預設關鍵字檔。
 *
 * 判斷方式（不需外部函式庫）：
 *   - 只能用 Big5 編碼的漢字 → 繁體字；只能用 GB2312 編碼的漢字 → 簡體字
 *   - 簡體字比繁體字多 → 簡體中文；有其他漢字 → 繁體中文（繁簡相同的字，例如「三星」，視為繁體）
 *   - 沒有漢字但有英文字母 → 英文
 */
public enum QueryLanguage {
    ZH_TW("繁體中文", "keywords.txt", "search_terms.txt"),
    ZH_CN("簡體中文", "keywords_zh_cn.txt", "search_terms_zh_cn.txt"),
    EN("英文", "keywords_en.txt", "search_terms_en.txt");

    /** 不分語言、每次都使用的關鍵字檔 */
    public static final Path COMMON_FILE = Path.of("keywords_common.txt");

    /** Big5 也收錄、但繁體中文幾乎不用的簡體字（例如「手机」的机、「苹果」的苹） */
    private static final String EXTRA_SIMPLIFIED = "机苹么";

    private final String label;
    private final Path file;
    private final Path topicFile;

    QueryLanguage(String label, String file, String topicFile) {
        this.label = label;
        this.file = Path.of(file);
        this.topicFile = Path.of(topicFile);
    }

    public String label() { return label; }
    public Path file() { return file; }
    /** 該語言的搜尋主題詞檔（例如英文用 search_terms_en.txt 的 cellphone）；不存在時改用繁中的 search_terms.txt */
    /** 該語言自己的主題詞檔（不改用繁中檔） */
    public Path ownTopicFile() { return topicFile; }

    public Path topicFile() {
        return java.nio.file.Files.exists(topicFile) ? topicFile : ZH_TW.topicFile;
    }

    public static QueryLanguage detect(String query) {
        if (query == null) return ZH_TW;
        CharsetEncoder big5 = Charset.forName("Big5").newEncoder();
        CharsetEncoder gb = Charset.forName("GB2312").newEncoder();
        int han = 0, trad = 0, simp = 0;
        boolean latin = false;
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (Character.isIdeographic(c)) {
                han++;
                if (EXTRA_SIMPLIFIED.indexOf(c) >= 0) { simp++; continue; }
                boolean inBig5 = big5.canEncode(c), inGb = gb.canEncode(c);
                if (inBig5 && !inGb) trad++;
                else if (inGb && !inBig5) simp++;
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin = true;
            }
        }
        if (han == 0) return latin ? EN : ZH_TW;
        return simp > trad ? ZH_CN : ZH_TW;
    }
}
