package util;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 讀取設定值：環境變數優先，其次是專案根目錄的 secrets.properties。
 * 金鑰不寫死在原始碼裡。
 */
public class Config {

    private final Properties props = new Properties();

    public Config(Path file) {
        if (Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                props.load(r);
            } catch (IOException e) {
                System.err.println("無法讀取 " + file + "：" + e.getMessage());
            }
        }
    }

    /** 取得設定值；兩邊都沒有或為空白時回傳 null */
    public String get(String key) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) {
            v = props.getProperty(key);
        }
        return (v == null || v.isBlank()) ? null : v.trim();
    }

    public int getInt(String key, int defaultValue) {
        String v = get(key);
        if (v == null) return defaultValue;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
