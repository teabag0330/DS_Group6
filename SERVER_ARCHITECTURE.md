# Beat Google — 3C 資訊推薦系統

> 第六組｜李兆恩、施舜寶、吳敘辰、林宏歷  
> 專案位置：`app/`（Spring Boot 網站專案，保留 `BeatGoogle/` 課堂核心資料結構並整合漸進式 3C 降級流程）

---

## 1. 這個專案在做什麼？

平常搜尋手機、筆電時，前幾名常被購物賣場、通訊行價格頁、公關新聞稿與導購農場文佔滿；而搜尋看似非 3C 的關鍵字（例如「馬里亞納海溝」）時，一般搜尋引擎也不會幫你找出 3C 相關的技術情報（例如「OPPO 馬里亞納 MariSilicon 晶片」）。

這個系統以**純手寫課堂資料結構（`KeywordList`、`WebTree`、`MaxHeap`）**為核心，結合輕量 Gemini Flash-Lite 切詞與「**手機 → 3C → 科技 → 非科技**」漸進式降級檢索，把真實評測、真實使用心得（PTT / Mobile01）與真實硬體規格（Spec）網頁排到最前面。

### 整體處理流程

```
使用者輸入搜尋字詞（例如：馬里亞納海溝 / 筆電 散熱 規格）
   │
   ▼
Phase 1：語言偵測 + Gemini Flash-Lite 切詞與 LCS 驗證
   ├── 1. 語言偵測（QueryLanguage：繁中 / 簡中 / 英文）
   ├── 2. Gemini Flash-Lite 拆分字詞、判斷各詞 is_3c 與撞名焦點 focus_term（如 馬里亞納）
   ├── 3. LCS 一致性驗證（>= 2/3 通過；不足重試最多 2 次）
   └── 4. 超時（8000ms）/ 達重試上限 / 無金鑰 → 自動降級為空白切詞
   │
   ▼
Phase 2 & 3：直接 3C 檢索 或 漸進式降級（手機 → 3C → 科技 → 非科技）+ 3 層 WebTree 計分
   ├── 若 overall_is_3c == true → 直接送出查詢（DIRECT_3C）
   ├── 若 overall_is_3c == false → 依序嘗試「手機 → 3C → 科技 → 非科技」
   │     （若根頁面命中 >= 3 個純硬體 3C 關鍵字且純硬體分 >= 15.0 達 3 筆即停止降級）
   ├── 平行爬取候選網頁（第 0 層）及最多 3 層同網域子網頁（深度 1 → 2 → 3，扇出 2,1,1）
   ├── HTML 清洗：移除 <script>、<style>、<noscript>、<nav>、<footer> 與導覽/登入等雜訊連結
   ├── 單頁計分（WordCounter + KeywordList 排序單向 Linked List）：
   │     countCap=10、標題 ×3（上限 2 次）、5:1 搜尋字詞上限、單詞 ±50 / Input 總分 60 上限
   └── WebTree 後序走訪（Post-order）套用深度衰減 0.4^depth 累加子樹分數
   │
   ▼
Phase 4：自製 MaxHeap Top-K + 衍生推薦詞 + Debug 拆解
   ├── 自製陣列式 MaxHeap（O(n) 建堆、O(k log n) extractMax）取前 K 名，同分依 searchRank
   ├── KeywordDeriver 從高分文章挑出相關 3C 推薦詞
   └── 回傳 JSON 與可展開的 Phase 1～4 Debug 檢視面板
```

---

## 2. 專案目錄與課堂資料結構對應（`app/`）

| 類別 | 檔案 / 路徑 | 核心角色與課堂重點 |
| :--- | :--- | :--- |
| **入口與設定** | `SearchApplication.java`<br>`config/SearchProperties.java` | 啟動 Spring Boot 與外部化參數管理 |
| **語言與詞庫** | `config/QueryLanguage.java`<br>`config/KeywordCatalog.java` | Big5 / GB2312 / Latin 語言偵測；讀取統一多語 JSON `keywords.json` |
| **資料結構核心** | `model/Keyword.java`<br>`model/KeywordNode.java`<br>`model/KeywordList.java` | **手寫單向 Linked List**：依 `|score|` 插入排序儲存命中詞，走訪 `outputScore()` 計總分 |
| **樹狀網站結構** | `model/WebNode.java`<br>`model/WebTree.java` | **3 層多叉樹**：後序走訪套用深度衰減 `0.4^depth` 累加子樹分數，前序蒐集全文 |
| **堆積排序** | `model/MaxHeap.java`<br>`service/RankingService.java` | **手寫完全二元最大堆積**：`heapifyUp` / `heapifyDown` / `extractMax` 取 Top-K |
| **AI 前處理** | `service/GeminiQueryService.java`<br>`model/QueryPreprocessResult.java` | 呼叫 Google AI Studio (`gemini-flash-lite-latest`)、LCS 驗證、重試與 8000ms 計時器降級 |
| **搜尋與爬蟲** | `provider/TavilySearchProvider.java`<br>`provider/MockSearchProvider.java`<br>`service/JsoupPageFetcher.java` | Tavily / Mock 候選檢索；Jsoup 清除 `<nav>`/`<footer>` 與腳本並抽取同網域子連結 |
| **計分與主流程** | `service/WordCounter.java`<br>`service/SiteScoringService.java`<br>`service/SearchOrchestrator.java` | 單頁計分、BFS 平行 3 層爬樹、`手機→3C→科技→非科技` 漸進降級串接 |
| **前端與測試** | `resources/keywords.json`<br>`resources/static/index.html`<br>`src/test/java/com/example/search/` | 多語/防農場/防公關詞庫、可展開 Phase 1～4 Debug 面板、15 項單元與整合測試 |

---

## 3. 計分規則與反效果修正摘要

### 3.1 為什麼移除複雜乘數、回歸 `BeatGoogle` 簡潔計分？
實測發現過多複雜乘數（例如無日期 0.85 折、`searchRank` 加分、多因子相乘）反而會誤傷真實論壇（Mobile01 / PTT / Spec 站常無標準 `<meta>` 日期）並把排在前面但被扣分的廣告頁拉起來。因此將計分簡化為直覺可解釋的 `WebTree` 後序深度衰減總分＋`MaxHeap` 排序：

1. **HTML 清洗與邊界比對**：移除 `<script>`、`<style>`、`<noscript>`、`<nav>`、<footer>，避免全站導覽列塞滿各品牌名稱干擾正文；短英文術語（`RAM`、`mm`、`nm`、`Hz`、`PWM`）只比對完整單字。
2. **標題加權與次數上限**：標題命中額外加計 `min(titleCount, 2) × weight × 3.0`。
3. **5:1 搜尋字詞上限**：使用者查詢詞彙在單頁的計分次數最多為「預設正權重關鍵字總次數 × 5」，確保沒有 3C 內涵的純百科／非科技頁面不會靠重複標題拿高分。
4. **單詞與 Input 總分上限**：單一關鍵字單頁不超過 `±50.0` 分，使用者輸入詞彙合計不超過 `60.0` 分，避免多詞查詢或標題黨壓過核心評測詞。
5. **多層子網頁深度衰減**：支援最多 3 層子網頁（`fanOut=2,1,1`、`maxPagesPerSite=6`），每深一層乘上 `0.4^depth`（第 0～3 層權重分別為 `1.0`、`0.4`、`0.16`、`0.064`）。

### 3.2 真實心得／Spec vs 農場／公關／通訊行詞庫調校
經過多輪真實搜尋與網頁原文檢閱（詳見 [ITERATION_LOG.md](file:///C:/Users/holly/Desktop/DS_Group6/ITERATION_LOG.md)），於 [keywords.json](file:///C:/Users/holly/Desktop/DS_Group6/app/src/main/resources/keywords.json) 納入：
- **加分項目**：晶片技術（`MariSilicon`、`SoC`、`NPU`、`自研晶片`、`製程`、`nm`、`算力`）、真實心得（`使用心得`、`入手`、`災情`、`通病`、`流暢度`、`帳面規格`、`批踢踢`、`出保`）、真實評測與 Spec（`雙烤`、`功耗牆`、`Geekbench`、`Cinebench`、`3DMark`、`PWM`、`TDP`）。
- **扣分項目**：農場懶人包與導購（`懶人包`、`好物分享`、`專家監製`、`人氣排行榜`、`獲得部分佣金`、`Dcard/PTT`、`淘寶網`、`蝦皮`、`酷澎`）、公關新聞稿（`新聞稿`、`重磅登場`、`震撼上市`、`早鳥優惠`、`品牌提供`）、通訊行與商城（`挑戰手機市場最低價`、`破盤`、`門號方案`、`門市據點`、`我要結帳`、`福利品`、`NT$`）。

---

## 4. 怎麼設定與執行（在 `app/` 資料夾）

### 設定 API 金鑰（未設定時皆有自動降級機制）
複製 `app/src/main/resources/secrets.properties.example` 成 `secrets.properties`（不會上傳 Git），或設定環境變數：
- `tavily.apiKey=...`（或環境變數 `TAVILY_API_KEY`；未設定時自動走 `MockSearchProvider`）
- `gemini.apiKey=...`（或環境變數 `GEMINI_API_KEY`；未設定時自動略過 AI 並降級為空白切詞）

### 執行測試與啟動網站（Windows PowerShell）
```powershell
cd C:\Users\holly\Desktop\DS_Group6\app
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'

# 跑單元與整合測試（15 項）
.\mvnw.cmd test

# 啟動網站（打開瀏覽器前往 http://localhost:8080/）
.\mvnw.cmd spring-boot:run
```

---

## 5. 小組分工與進度

| 成員 | 負責部分 | 負責模組 |
| :--- | :--- | :--- |
| **林宏歷** | 前端頁面與 Demo | `index.html`（結果呈現、可展開 Phase 1～4 Debug 面板、3 層子網頁展開） |
| **李兆恩** | 搜尋來源、AI 與 API | `GeminiQueryService`、`TavilySearchProvider`、`MockSearchProvider`、`SearchController` |
| **施舜寶** | 抓網頁與多語關鍵字詞庫 | `JsoupPageFetcher`、`WordCounter`、`QueryLanguage`、統一 JSON `keywords.json` |
| **吳敘辰** | 資料結構與主流程 | `KeywordList`、`WebTree`、`MaxHeap`、`RankingService`、`KeywordDeriver`、`SearchOrchestrator` |

- **目前進度**：完成架構精簡與 `BeatGoogle` 資料結構合併、漸進式降級檢索、4 輪真實搜尋與網頁檢閱迭代（見 [ITERATION_GOAL.md](file:///C:/Users/holly/Desktop/DS_Group6/ITERATION_GOAL.md) 與 [ITERATION_LOG.md](file:///C:/Users/holly/Desktop/DS_Group6/ITERATION_LOG.md)），15 項自動化測試全數通過。
