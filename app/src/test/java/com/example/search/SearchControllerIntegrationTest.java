package com.example.search;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"tavily.enabled=false"})
@AutoConfigureMockMvc
class SearchControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void indexPageLoads() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk());
    }

    @Test
    void searchReturnsRankedSitesWithSubpagesAndDerivedKeywords() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "筆電 散熱").param("topK", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider", is("mock")))
                .andExpect(jsonPath("$.results", hasSize(5)))
                .andExpect(jsonPath("$.results[0].url", is("mock://review.example.com/laptop-thermal-deep")))
                .andExpect(jsonPath("$.results[0].subpageCount", is(2)))
                .andExpect(jsonPath("$.results[4].url", is("mock://shop.example.com/laptop-promo")))
                .andExpect(jsonPath("$.derivedKeywords", hasSize(greaterThan(0))));
    }

    @Test
    void missingQueryReturnsBadRequest() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isNotEmpty());
    }
}
