# Beat Google — 3C 資訊推薦系統（精簡課堂架構版）

> 第六組｜李兆恩、施舜寶、吳敘辰、林宏歷  
> 專案位置：`app/`（Spring Boot 網站專案，保留 `BeatGoogle/` 課堂資料結構與簡潔計分邏輯）

---

## 1. 系統目標與處理流程

平常搜尋手機、筆電時，前幾名常被購物清單、多產品排行榜（例如「10 大電競筆電推薦」）、公關新聞稿與導購農場文佔據；而搜尋跨領域關鍵字（例如「馬里亞納海溝」）時，一般搜尋引擎也不會優先帶出 3C 相關資訊（例如「OPPO 馬里亞納晶片」）。

本系統以**手寫課堂資料結構（`KeywordList`、`WebTree`、`MaxHeap`）**為核心，搭配輕量 Gemini Flash-Lite 切詞與「**手機 → 3C → 科技 → 非科技**」漸進式降級，並透過**正向總分壓縮上限＋營銷折扣演算法**把真實心得與真實規格推到最前面。

```
使用者輸入查詢（例：馬里亞納海溝 / 電競筆電推薦）
   │
   ▼
Phase 1｜語言偵測 + Gemini Flash-Lite 切詞與 LCS 驗證
   ├── 1. Big5 / GB2312 / Latin 偵測語系（繁中 / 簡中 / 英文）
   ├── 2. Gemini 拆分詞彙、判定各詞 is_3c 與撞名焦點 focus_term（如 馬里亞納）
   ├── 3. 字元級 LCS 相似度 >= 2/3（不足最多重試 2 次）
   └── 4. 超過 8000ms / 重試失敗 / 無金鑰 → 降級採用空白切詞
   │
   ▼
Phase 2 & 3｜漸進式 3C 降級檢索 + 三層 WebTree 計分
   ├── overall_is_3c = true  → 直接搜尋（DIRECT_3C）
   ├── overall_is_3c = false → 依序降級「手機 → 3C → 科技 → 非科技」
   │     （純硬體 3C 詞 >= 3 種且純硬體分 >= 15.0 達 3 筆即停止降級）
   ├── Jsoup 爬取第 0 層主頁及最多 3 層同網域子網頁（扇出 2,1,1，單站最多 6 頁）
   ├── 清除 <script>、<style>、<noscript>、<nav>、<footer> 避免導覽列雜訊
   └── WordCounter（KeywordList 單向 Linked List）單頁計分 + WebTree 後序深度衰減 0.4^depth
   │
   ▼
Phase 4｜手寫 MaxHeap Top-K + 衍生推薦詞 + Debug 拆解
   ├── MaxHeap（O(n) 建堆、O(k log n) extractMax）依 WebTree 總分取前 K 名（同分比 searchRank）
   └── 回傳結果與可展開的 Phase 1～4 Debug 面板
```

---

## 2. 精簡後的架構模組與課堂資料結構

| 層級 | 檔案 | 職責（課堂解說重點） |
| :--- | :--- | :--- |
| **資料結構核心** | `model/Keyword.java`<br>`model/KeywordNode.java`<br>`model/KeywordList.java` | **手寫單向 Linked List**：依 `|score|` 插入排序儲存網頁命中關鍵字 |
| **多層網站樹** | `model/WebNode.java`<br>`model/WebTree.java` | **3 層多叉樹**：後序遍歷累加（套用 `0.4^depth` 深度衰減）、前序蒐集全文 |
| **最大堆積** | `model/MaxHeap.java`<br>`service/RankingService.java` | **手寫完全二元最大堆積**：`heapifyUp` / `heapifyDown` / `extractMax` 取 Top-K |
| **語系與詞庫** | `config/QueryLanguage.java`<br>`config/KeywordCatalog.java`<br>`resources/keywords.json` | 偵測繁中／簡中／英文，統一 JSON 管理三語詞庫、晶片詞、心得詞與營銷負向詞 |
| **AI 前處理** | `service/GeminiQueryService.java` | Google AI Studio (`gemini-flash-lite-latest`) 切詞、LCS 檢查與 8000ms 計時器 |
| **抓頁與計分** | `service/JsoupPageFetcher.java`<br>`service/WordCounter.java`<br>`service/SiteScoringService.java` | 清除頁首頁尾抓正文、3 層 BFS 平行爬樹、單頁上限與營銷折扣計分 |
| **主控與介面** | `service/SearchOrchestrator.java`<br>`controller/SearchController.java`<br>`static/index.html` | 漸進降級控制、`/api/search` 介面、可展開的 Phase 1～4 Debug 面板 |

---

## 3. 單頁計分與抗營銷反超演算法

針對「**多產品推薦文（如『10 大電競筆電推薦』）同時命中大量正向規格詞，導致分數反超無營銷詞的真實心得**」問題，採用**「上限壓縮 + 營銷純度折扣」**（僅數行程式碼、無複雜黑箱參數）：

1. **單詞與標題保護**：
   - 內文單一關鍵字最多計 `countCap = 10` 次；標題命中額外加計 `min(titleCount, 2) × weight × 3.0`；單一關鍵字得分上限 `±50.0`。
   - **5:1 搜尋字詞上限**：使用者查詢字詞的計分次數最多為「預設正權重關鍵字出現總次數 × 5」，防止非 3C 頁面靠重複搜尋字衝高分數。
2. **正向總分軟上限壓縮（`maxPositiveScore = 250.0`）**：
   - 若單頁正向總分 $P_{\text{raw}} > 250$，超出部分壓縮為 `10%`：
     $$P_{\text{eff}} = \min(P_{\text{raw}}, 250) + 0.1 \times \max(0,\ P_{\text{raw}} - 250)$$
   - **效果**：避免 10 款筆電排行榜靠詞海堆積到 `+1000` 分，同時仍保留乾淨長篇評測之間的區別度。
3. **營銷純度折扣（`marketingDiscount`）**：
   - 統計單頁命中負向營銷／農場／電商詞的**種類數 $k$**（如 `排行榜`、`好物推薦`、`酷澎`、`momo購物`、`懶人包`、`破盤`）：
     $$\text{discount} = \max(0.20,\ 1.0 - 0.15 \times k)$$
     $$\text{pageScore} = (P_{\text{eff}} \times \text{discount}) + N$$
     （其中 $N \le 0$ 為所有負向關鍵字扣分總和）
   - **效果**：
     - 純心得／純規格站（$k = 0$）：`discount = 1.0`，保留 **100%** 正向分。
     - 含 `4` 種營銷詞的推薦排行榜（$k = 4$）：`discount = 0.40`，正向分先打 4 折再扣負向分，**即使抄了 10 台筆電規格也贏不了乾淨的真實心得**。

---

## 4. 設定與執行（`app/` 資料夾）

### 金鑰設定（未設定時自動降級，不影響啟動）
複製 `app/src/main/resources/secrets.properties.example` 為 `secrets.properties`（已列入 `.gitignore`）：
- `tavily.apiKey=...`（未設定時自動走 `MockSearchProvider`）
- `gemini.apiKey=...`（未設定時自動降級為空白切詞）

### Windows PowerShell 執行指令
```powershell
cd C:\Users\holly\Desktop\DS_Group6\app
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'

# 執行單元與整合測試
.\mvnw.cmd test

# 啟動網站伺服器（瀏覽器開啟 http://localhost:8080/）
.\mvnw.cmd spring-boot:run
```

---

## 5. 小組分工與實測紀錄

| 成員 | 負責部分 | 對應模組 |
| :--- | :--- | :--- |
| **林宏歷** | 前端頁面與 Demo | `index.html`（排名結果、可展開 Phase 1～4 Debug 面板、3 層子網頁展開） |
| **李兆恩** | 搜尋來源、AI 與 API | `GeminiQueryService`、`TavilySearchProvider`、`MockSearchProvider`、`SearchController` |
| **施舜寶** | 抓網頁與多語關鍵字詞庫 | `JsoupPageFetcher`、`WordCounter`、`QueryLanguage`、`keywords.json` |
| **吳敘辰** | 資料結構與主流程 | `KeywordList`、`WebTree`、`MaxHeap`、`RankingService`、`KeywordDeriver`、`SearchOrchestrator` |

- 詳細迭代目標與每輪實測分析請見：[ITERATION_GOAL.md](file:///C:/Users/holly/Desktop/DS_Group6/ITERATION_GOAL.md) 與 [ITERATION_LOG.md](file:///C:/Users/holly/Desktop/DS_Group6/ITERATION_LOG.md)。
