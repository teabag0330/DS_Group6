package com.example.search.controller;

import com.example.search.model.SearchResponse;
import com.example.search.service.SearchOrchestrator;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * REST endpoint exposing /api/search aligned with For_HW8 response conventions.
 */
@RestController
public class SearchController {
    private final SearchOrchestrator orchestrator;

    public SearchController(SearchOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @GetMapping("/api/search")
    public ResponseEntity<SearchResponse> search(
            @RequestParam(value = "q", required = false) String query,
            @RequestParam(value = "topK", required = false) Integer topK
    ) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(new SearchResponse(q, orchestrator.resolveActiveProvider().providerName(),
                            List.of(), List.of(), "請輸入搜尋字詞。"));
        }
        try {
            return ResponseEntity.ok(orchestrator.search(q, topK));
        } catch (RestClientException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(new SearchResponse(q, "tavily", List.of(), List.of(),
                            "搜尋服務暫時無法使用：" + e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new SearchResponse(q, "error", List.of(), List.of(),
                            "系統處理異常：" + e.getMessage()));
        }
    }
}
