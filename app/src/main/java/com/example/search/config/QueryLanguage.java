package com.example.search.config;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;

/**
 * Detects user query language (Traditional Chinese, Simplified Chinese, or English)
 * using built-in Big5 / GB2312 charset encoders without external dependencies.
 */
public enum QueryLanguage {
    ZH_TW("繁體中文", "zh_tw"),
    ZH_CN("簡體中文", "zh_cn"),
    EN("英文", "en");

    /** Simplified characters that also exist in Big5 but are rarely used in Traditional Chinese. */
    private static final String EXTRA_SIMPLIFIED = "机苹么";

    private final String label;
    private final String jsonKey;

    QueryLanguage(String label, String jsonKey) {
        this.label = label;
        this.jsonKey = jsonKey;
    }

    public String label() {
        return label;
    }

    public String jsonKey() {
        return jsonKey;
    }

    public static QueryLanguage detect(String query) {
        if (query == null || query.isBlank()) {
            return ZH_TW;
        }
        CharsetEncoder big5 = Charset.forName("Big5").newEncoder();
        CharsetEncoder gb = Charset.forName("GB2312").newEncoder();
        int han = 0;
        int trad = 0;
        int simp = 0;
        boolean latin = false;

        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (Character.isIdeographic(c)) {
                han++;
                if (EXTRA_SIMPLIFIED.indexOf(c) >= 0) {
                    simp++;
                    continue;
                }
                boolean inBig5 = big5.canEncode(c);
                boolean inGb = gb.canEncode(c);
                if (inBig5 && !inGb) {
                    trad++;
                } else if (inGb && !inBig5) {
                    simp++;
                }
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin = true;
            }
        }
        if (han == 0) {
            return latin ? EN : ZH_TW;
        }
        return simp > trad ? ZH_CN : ZH_TW;
    }
}
