package com.example.search.controller;

import com.example.search.service.TavilySearchService;
import com.example.search.service.TavilySearchService.SearchResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;

import java.util.List;

@RestController
public class SearchController {

    @Autowired
    private TavilySearchService searchService;

    // API 端點：GET /api/search?q=關鍵字
    @GetMapping("/api/search")
    public ResponseEntity<SearchResponse> search(@RequestParam("q") String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(new SearchResponse(q, List.of(), "請輸入搜尋字詞。"));
        }
        if (!searchService.isConfigured()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new SearchResponse(q, List.of(), "尚未設定 Tavily API 金鑰。"));
        }
        try {
            List<SearchResult> results = searchService.search(q);
            return ResponseEntity.ok(new SearchResponse(q, results, null));
        } catch (RestClientException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(new SearchResponse(q, List.of(), "搜尋服務暫時無法使用：" + e.getMessage()));
        }
    }

    // 回傳給前端的 JSON 格式
    public record SearchResponse(String query, List<SearchResult> results, String error) {}
}
