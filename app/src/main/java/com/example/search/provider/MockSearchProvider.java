package com.example.search.provider;

import com.example.search.model.SearchCandidate;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Fallback offline mock provider used automatically when no Tavily API key is configured.
 */
@Component
@Order(100)
public class MockSearchProvider implements SearchProvider {

    @Override
    public String providerName() {
        return "mock";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public List<SearchCandidate> search(String query, int maxResults) {
        List<SearchCandidate> candidates = List.of(
                new SearchCandidate(
                        "【雙11限時下殺】輕薄筆電 立即購買 領取優惠券 折扣碼",
                        "mock://shop.example.com/laptop-promo",
                        "限時優惠 折扣碼 立即下單 加入購物車 領取優惠券 蝦皮優選 賣場 分期零利率 免運券 售完不補 點此購買 筆電 散熱",
                        1,
                        "2026-11-11"
                ),
                new SearchCandidate(
                        "2026 輕薄筆電散熱深度實測：雙烤溫度測試與續航評比",
                        "mock://review.example.com/laptop-thermal-deep",
                        "本次開箱針對 筆電 散熱 進行 雙烤 與 溫度測試，實測 均溫板 與 導熱管 散熱表現。"
                                + " 續航測試 採用 PCMark 與 Cinebench 跑分，配備 32GB LPDDR5 記憶體、OLED 120Hz DCI-P3 螢幕，重量 1.35kg。"
                                + " 優缺點 與 規格比較：效能釋放 穩定不 降頻，風扇噪音 約 41dB。",
                        2,
                        "2026-11-15"
                ),
                new SearchCandidate(
                        "2026 必買推薦 5 款高CP值筆電懶人包（含聯盟行銷連結）",
                        "mock://affiliate.example.com/clickbait-top5",
                        "本文包含 聯盟行銷 導購連結 與 推薦碼，點此購買 可享 優惠碼 與 限時搶購。簡單介紹 筆電 重量 與 記憶體 16GB。",
                        3,
                        "2026-10-01"
                ),
                new SearchCandidate(
                        "使用心得與災情討論：新款輕薄筆電散熱與續航表現",
                        "mock://forum.example.com/mobile01-user-experience",
                        "入手兩週 使用心得：文書 續航力 約 11 小時，支援 100W PD GaN 快充，連接埠 有 Thunderbolt。"
                                + " 缺點 是 記憶體 焊死 無法擴充，高負載時略微發熱但無嚴重 降頻 或 通病。",
                        4,
                        "2026-11-20"
                ),
                new SearchCandidate(
                        "CSS 排版筆記：margin 10mm 與前端動畫記錄",
                        "mock://css.example.com/unrelated-blog",
                        "今天練習前端排版與網頁設計，完全沒有 3C 產品評測內容。",
                        5,
                        "2022-05-01"
                )
        );
        return candidates.subList(0, Math.min(maxResults, candidates.size()));
    }
}
