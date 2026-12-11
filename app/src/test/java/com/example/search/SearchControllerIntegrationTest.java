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

@SpringBootTest(properties = {"tavily.enabled=false", "gemini.enabled=false"})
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
    void searchReturnsRankedSitesWith3LayerSubpagesAndBreakdown() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "筆電 散熱").param("topK", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider", is("mock")))
                .andExpect(jsonPath("$.aiPreprocess.status", is("NO_KEY_FALLBACK")))
                .andExpect(jsonPath("$.aiPreprocess.detectedLanguage", is("繁體中文")))
                .andExpect(jsonPath("$.aiPreprocess.overallIs3c", is(true)))
                .andExpect(jsonPath("$.results", hasSize(5)))
                .andExpect(jsonPath("$.results[0].url", is("mock://review.example.com/laptop-thermal-deep")))
                .andExpect(jsonPath("$.results[0].subpageCount", is(4)))
                .andExpect(jsonPath("$.results[0].subpages[0].depth", is(1)))
                .andExpect(jsonPath("$.results[0].subpages[1].depth", is(2)))
                .andExpect(jsonPath("$.results[0].subpages[2].depth", is(3)))
                .andExpect(jsonPath("$.results[0].subpages[3].depth", is(1)))
                .andExpect(jsonPath("$.results[0].scoreBreakdown.default3cScore", greaterThan(0.0)))
                .andExpect(jsonPath("$.debugTrace.candidateCount", is(5)))
                .andExpect(jsonPath("$.debugTrace.degradationSteps[0].tier", is("DIRECT_3C")))
                .andExpect(jsonPath("$.debugTrace.scoringConfig.maxKeywordScore", is(50.0)))
                .andExpect(jsonPath("$.debugTrace.scoringConfig.maxInputScore", is(60.0)))
                .andExpect(jsonPath("$.results[4].url", is("mock://shop.example.com/laptop-promo")))
                .andExpect(jsonPath("$.derivedKeywords", hasSize(greaterThan(0))));
    }

    @Test
    void non3cQueryTriggersProgressiveDegradationStartingFromPhone() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "馬里亞納海溝").param("topK", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiPreprocess.overallIs3c", is(false)))
                .andExpect(jsonPath("$.debugTrace.degradationSteps[0].tier", is("手機")))
                .andExpect(jsonPath("$.debugTrace.degradationSteps[0].querySent", is("手機 馬里亞納海溝")));
    }

    @Test
    void missingQueryReturnsBadRequest() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isNotEmpty());
    }
}
