package com.example.search.model;

import java.util.List;

/**
 * 單一網頁清洗後的純文字與計分結果。
 */
public record WebPageResult(
        String url,
        String title,
        String snippet,
        String plainText,
        List<Keyword.Match> matches,
        double pageScore,
        int depth,
        boolean fetched,
        String fetchError,
        double titleScore,
        double hardware3cScore,
        int hardware3cDistinctCount,
        int negativeDistinctCount,
        double marketingDiscount,
        boolean queryCapTriggered,
        boolean positiveCapTriggered
) {
    public WebPageResult(
            String url,
            String title,
            String snippet,
            String plainText,
            List<Keyword.Match> matches,
            double pageScore
    ) {
        this(url, title, snippet, plainText, matches, pageScore,
                0, true, null, 0.0, 0.0, 0, 0, 1.0, false, false);
    }
}
