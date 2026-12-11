package com.example.search;

import com.example.search.model.SearchCandidate;
import com.example.search.phase2.TavilySearchProvider;
import com.example.search.phase3.PageFetcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 整合測試：只在測試裡用 Mockito 模擬 Tavily 與抓網頁回傳，確保正式程式碼不夾帶假資料。
 */
@SpringBootTest(properties = {"tavily.enabled=false", "gemini.enabled=false", "openai.enabled=false"})
@AutoConfigureMockMvc
class SearchControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TavilySearchProvider tavilySearchProvider;

    @MockitoBean
    private PageFetcher pageFetcher;

    @BeforeEach
    void setUpStubs() {
        when(tavilySearchProvider.providerName()).thenReturn("tavily");
        when(tavilySearchProvider.search(anyString(), anyInt())).thenReturn(List.of(
                new SearchCandidate(
                        "【雙11限時下殺】輕薄筆電 立即購買 領取優惠券 折扣碼",
                        "https://shop.test/laptop-promo",
                        "限時優惠 折扣碼 立即下單 加入購物車 領取優惠券 蝦皮優選 賣場 分期零利率 免運券 售完不補 點此購買 筆電 散熱",
                        1
                ),
                new SearchCandidate(
                        "2026 輕薄筆電散熱深度實測：雙烤溫度測試與續航評比",
                        "https://review.test/laptop-thermal-deep",
                        "本次開箱針對 筆電 散熱 進行 雙烤 與 溫度測試，實測 均溫板 與 導熱管 散熱表現。"
                                + " 續航測試 採用 PCMark 與 Cinebench 跑分，配備 32GB LPDDR5 記憶體、OLED 120Hz DCI-P3 螢幕，重量 1.35kg。"
                                + " 優缺點 與 規格比較：效能釋放 穩定不 降頻，風扇噪音 約 41dB。",
                        2
                ),
                new SearchCandidate(
                        "2026 必買推薦 5 款高CP值筆電懶人包（含聯盟行銷連結）",
                        "https://affiliate.test/clickbait-top5",
                        "本文包含 聯盟行銷 導購連結 與 推薦碼，點此購買 可享 優惠碼 與 限時搶購。簡單介紹 筆電 重量 與 記憶體 16GB。",
                        3
                ),
                new SearchCandidate(
                        "使用心得與災情討論：新款輕薄筆電散熱與續航表現",
                        "https://forum.test/mobile01-user-experience",
                        "入手兩週 使用心得：文書 續航力 約 11 小時，支援 100W PD GaN 快充，連接埠 有 Thunderbolt。"
                                + " 缺點 是 記憶體 焊死 無法擴充，高負載時略微發熱但無嚴重 降頻 或 通病。",
                        4
                ),
                new SearchCandidate(
                        "CSS 排版筆記：margin 10mm 與前端動畫記錄",
                        "https://css.test/unrelated-blog",
                        "今天練習前端排版與網頁設計，完全沒有 3C 產品評測內容。",
                        5
                )
        ));

        when(pageFetcher.fetch(anyString(), anyString(), anyString(), anyInt())).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            String title = inv.getArgument(1);
            String snippet = inv.getArgument(2);
            int maxLinks = inv.getArgument(3);

            if ("https://review.test/laptop-thermal-deep".equals(url)) {
                List<String> children = List.of(
                        "https://review.test/laptop-thermal-deep/stress-test",
                        "https://review.test/laptop-thermal-deep/battery-life"
                );
                return new PageFetcher.FetchedPage(title, title + " " + snippet,
                        children.subList(0, Math.min(maxLinks, children.size())));
            }
            if ("https://review.test/laptop-thermal-deep/stress-test".equals(url)) {
                List<String> children = maxLinks > 0
                        ? List.of("https://review.test/laptop-thermal-deep/stress-test/fan-curve")
                        : List.of();
                return new PageFetcher.FetchedPage("雙烤溫度測試與降頻分析",
                        "雙烤 壓力測試 燒機 溫度測試 均溫板 導熱管 散熱表現 降頻", children);
            }
            if ("https://review.test/laptop-thermal-deep/stress-test/fan-curve".equals(url)) {
                List<String> children = maxLinks > 0
                        ? List.of("https://review.test/laptop-thermal-deep/stress-test/fan-curve/noise-db")
                        : List.of();
                return new PageFetcher.FetchedPage("風扇轉速曲線與溫控調校",
                        "溫控 效能釋放 滿血版 風扇噪音 散熱表現 實測", children);
            }
            if ("https://review.test/laptop-thermal-deep/stress-test/fan-curve/noise-db".equals(url)) {
                return new PageFetcher.FetchedPage("實測分貝與表面溫度分佈",
                        "溫度測試 風扇噪音 散熱 實測 優缺點", List.of());
            }
            if ("https://review.test/laptop-thermal-deep/battery-life".equals(url)) {
                return new PageFetcher.FetchedPage("續航測試與快充實測",
                        "續航測試 PCMark 續航力 75 Wh 100W PD GaN 快充 優缺點", List.of());
            }
            return new PageFetcher.FetchedPage(title, title + " " + snippet, List.of());
        });
    }

    @Test
    void indexPageLoads() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk());
    }

    @Test
    void searchReturnsRankedSitesWith2LayerSubpagesAndBreakdown() throws Exception {
        mockMvc.perform(get("/api/search").param("q", "筆電 散熱").param("topK", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider", is("tavily")))
                .andExpect(jsonPath("$.aiPreprocess.status", is("NO_KEY_FALLBACK")))
                .andExpect(jsonPath("$.aiPreprocess.detectedLanguage", is("繁體中文")))
                .andExpect(jsonPath("$.aiPreprocess.overallIs3c", is(true)))
                .andExpect(jsonPath("$.results", hasSize(5)))
                .andExpect(jsonPath("$.results[0].url", is("https://review.test/laptop-thermal-deep")))
                .andExpect(jsonPath("$.results[0].subpageCount", is(3)))
                .andExpect(jsonPath("$.results[0].subpages[0].depth", is(1)))
                .andExpect(jsonPath("$.results[0].subpages[1].depth", is(2)))
                .andExpect(jsonPath("$.results[0].subpages[2].depth", is(1)))
                .andExpect(jsonPath("$.results[0].scoreBreakdown.hardware3cScore", greaterThan(0.0)))
                .andExpect(jsonPath("$.results[0].scoreBreakdown.marketingDiscount", is(1.0)))
                .andExpect(jsonPath("$.debugTrace.candidateCount", is(5)))
                .andExpect(jsonPath("$.debugTrace.degradationSteps[0].tier", is("DIRECT_3C")))
                .andExpect(jsonPath("$.results[4].url", is("https://shop.test/laptop-promo")))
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
