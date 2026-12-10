package util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import model.Keyword;

/**
 * 讀取關鍵字設定檔（keywords.txt、keywords_zh_cn.txt、keywords_en.txt、keywords_common.txt）。
 *
 * 格式：每行「關鍵字, 權重」；# 開頭為註解；空白行忽略。
 * 格式錯誤的行會印出警告並略過；重複的關鍵字（不分大小寫）只採用第一次的設定。
 */
public final class KeywordLoader {

    private KeywordLoader() {}

    public static List<Keyword> load(Path file) throws IOException {
        return parse(Files.readAllLines(file, StandardCharsets.UTF_8), file.toString());
    }

    public static List<Keyword> parse(List<String> lines, String source) {
        List<Keyword> keys = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (i == 0 && line.startsWith("﻿")) line = line.substring(1).strip(); // UTF-8 BOM
            if (line.isEmpty() || line.startsWith("#")) continue;

            int comma = line.lastIndexOf(',');
            if (comma < 0) comma = line.lastIndexOf('，'); // 全形逗號也接受
            if (comma <= 0) {
                warn(source, i, "缺少「, 權重」：" + line);
                continue;
            }
            String name = line.substring(0, comma).strip();
            String weightText = line.substring(comma + 1).strip();
            double weight;
            try {
                weight = Double.parseDouble(weightText);
            } catch (NumberFormatException e) {
                warn(source, i, "權重不是數字：" + weightText);
                continue;
            }
            if (name.isEmpty() || !Double.isFinite(weight)) {
                warn(source, i, "關鍵字或權重無效：" + line);
                continue;
            }
            if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                warn(source, i, "關鍵字重複，已略過：" + name);
                continue;
            }
            keys.add(new Keyword(name, weight));
        }
        return keys;
    }

    /**
     * 依序讀取多個關鍵字檔並合併（例如繁中、簡中、英文三個版本）。
     * 不存在的檔案會略過；全部都不存在時丟出 NoSuchFileException。
     * 不同檔案間重複的關鍵字（不分大小寫）只採用最先讀到的設定。
     */
    public static List<Keyword> loadAll(List<Path> files) throws IOException {
        List<Keyword> keys = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean any = false;
        for (Path file : files) {
            if (!Files.exists(file)) continue;
            any = true;
            for (Keyword k : load(file)) {
                if (seen.add(k.getName().toLowerCase(Locale.ROOT))) keys.add(k);
                else System.err.println("[keywords] " + file + " 的「" + k.getName() + "」與前面的檔案重複，已略過");
            }
        }
        if (!any) throw new java.nio.file.NoSuchFileException(files.toString());
        return keys;
    }

    /**
     * 依使用者搜尋的語言篩選關鍵字：去掉「只屬於其他語言檔」的關鍵字。
     * 該語言的檔案、keywords_common.txt，以及使用者在網頁上自己加的關鍵字都會保留。
     */
    public static List<Keyword> forLanguage(List<Keyword> keys, QueryLanguage lang) {
        Set<String> own = names(lang.file());
        own.addAll(names(QueryLanguage.COMMON_FILE));
        Set<String> other = new HashSet<>();
        for (QueryLanguage l : QueryLanguage.values()) {
            if (l != lang) other.addAll(names(l.file()));
        }
        List<Keyword> result = new ArrayList<>();
        for (Keyword k : keys) {
            String n = k.getName().toLowerCase(Locale.ROOT);
            if (!other.contains(n) || own.contains(n)) result.add(k);
        }
        return result;
    }

    /** 關鍵字檔裡的名稱（小寫）；檔案不存在或讀不到時回傳空集合 */
    private static Set<String> names(Path file) {
        Set<String> set = new HashSet<>();
        if (!Files.exists(file)) return set;
        try {
            for (Keyword k : load(file)) set.add(k.getName().toLowerCase(Locale.ROOT));
        } catch (IOException e) {
            System.err.println("[keywords] 無法讀取 " + file + "：" + e.getMessage());
        }
        return set;
    }

    /** 讀取一行一個詞的清單（search_terms.txt）；忽略註解、空白行與重複 */
    public static List<String> loadTerms(Path file) throws IOException {
        List<String> terms = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.replace("﻿", "").strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (seen.add(line.toLowerCase(Locale.ROOT))) terms.add(line);
        }
        return terms;
    }

    private static void warn(String source, int lineIndex, String msg) {
        System.err.println("[keywords] " + source + " 第 " + (lineIndex + 1) + " 行 " + msg);
    }
}
