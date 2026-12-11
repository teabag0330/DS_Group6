package com.example.search.phase3;

import java.util.List;

/**
 * 【Phase 3 介面】抓網頁工具規格
 * 定義「給定網址 → 回傳標題、純文字正文、同網域子連結」的介面（方便單元測試抽換）。
 */
public interface PageFetcher {

    /** 單一網頁抓取後的整理結果 */
    record FetchedPage(
            String title,
            String plainText,
            List<String> sameDomainChildUrls,
            boolean fetched,
            String fetchError
    ) {
        public FetchedPage(String title, String plainText, List<String> sameDomainChildUrls) {
            this(title, plainText, sameDomainChildUrls, true, null);
        }
    }

    FetchedPage fetch(String url, String fallbackTitle, String fallbackSnippet, int maxChildLinks);
}
