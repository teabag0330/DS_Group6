# Beat Google — 3C 資訊推薦系統架構

> 第六組｜李兆恩、施舜寶、吳敘辰、林宏歷  
> 主程式位置：`app/`（Spring Boot + JDK 21）

---

## 1. 系統目標與主流程

本系統針對消費性電子（3C）資訊檢索設計，解決一般搜尋結果充斥導購排行榜、電商頁面與新聞稿的問題；遇到跨領域或撞名查詢（例如「馬里亞納海溝」）時，也會優先推薦具 3C 關聯的技術內容（例如「OPPO 馬里亞納晶片」）。

```
使用者輸入查詢
   │
   ▼
Phase 1｜AI 切詞與 3C 判斷（OpenAiQueryService）
   ├── 1. 呼叫 OpenAI gpt-4o-mini 進行切詞、判斷 is_3c 與撞名焦點 focus_term
   ├── 2. 動態規劃字元級 LCS 相似度驗證（>= 2/3，不足最多重試 2 次）
   └── 3. 超過 6000ms 或未設定金鑰時，自動採用空白切詞
   │
   ▼
Phase 2｜搜尋檢索與兩層 3C 策略（TavilySearchService + SearchOrchestrator）
   ├── overall_is_3c = true  → 直接搜尋（DIRECT_3C）
   ├── overall_is_3c = false → 先搜尋「手機 + 查詢／焦點詞」；若硬體 3C 命中 < 3 筆，再搜尋原查詢
   └── 呼叫 Tavily Search API（include_raw_content: true），去重網址與標題
   │
   ▼
Phase 3｜網頁樹建立與抗營銷計分（SiteScoringService + WordCounter + JsoupPageFetcher）
   ├── 站點與子網頁皆以 parallelStream() 平行處理
   ├── 主頁優先使用 Tavily raw_content 計分並擷取同網域連結；無正文時以 Jsoup 抓頁並清除頁首頁尾
   ├── 針對非負分頁展開最多 2 層同網域子網頁（扇出 2、1，單站最多 5 頁，Jsoup 逾時 2000ms）
   └── WordCounter 以 KeywordList 計分並算出 WebTree 後序深度衰減總分（0.4^depth）
   │
   ▼
Phase 4｜Top-K 排名與相關詞推薦（RankingService + LcsSuggester）
   ├── 使用手寫 MaxHeap 依 WebTree 總分取出前 K 名（同分時原搜尋名次較前者優先）
   └── 以 LcsSuggester 跨站標題最長共同子字串（輔以高頻詞補位）產出相關搜尋詞
```

---

## 2. 模組與資料結構（`app/`）

| 分類 | 檔案 | 職責 |
| :--- | :--- | :--- |
| **單向鏈結串列** | `model/Keyword.java`<br>`model/KeywordNode.java`<br>`model/KeywordList.java` | 儲存網頁命中的關鍵字明細，依 `\|score\|` 由大到小排序並走訪計算單頁貢獻 |
| **多層網站樹** | `model/WebNode.java`<br>`model/WebTree.java`<br>`model/WebPageResult.java` | 建構主頁與 2 層子網頁樹狀結構；支援後序遍歷計分與前序蒐集全文 |
| **最大堆積** | `model/MaxHeap.java` | 陣列式完全二元最大堆積，提供 $O(n)$ 建堆與 $O(k \log n)$ `extractMax()` |
| **詞庫設定** | `config/KeywordCatalog.java`<br>`resources/keywords.json`<br>`resources/stopwords.txt` | 統一載入全站正向詞（晶片、實測、mobile01/PTT 心得）、負向營銷詞與主題同義詞 |
| **Phase 1** | `phase1/OpenAiQueryService.java` | OpenAI `gpt-4o-mini` 切詞、3C 判斷、DP LCS 驗證與 `6000ms` 計時器 |
| **Phase 2** | `phase2/TavilySearchService.java` | 呼叫 Tavily API（含 `include_raw_content: true`）取得候選網頁與正文 |
| **Phase 3** | `phase3/JsoupPageFetcher.java`<br>`phase3/WordCounter.java`<br>`phase3/SiteScoringService.java` | 子連結抽取、HTML 雜訊過濾、2 層 `parallelStream()` 爬樹與單頁抗營銷計分 |
| **Phase 4** | `phase4/RankingService.java`<br>`phase4/LcsSuggester.java` | 呼叫 `MaxHeap` 排名；以 DP 計算跨站標題最長共同子字串推薦相關詞 |
| **主控與介面** | `service/SearchOrchestrator.java`<br>`controller/SearchController.java`<br>`model/SearchResponse.java`<br>`resources/static/index.html` | 串聯 Phase 1～4 流程、提供 `/api/search` 端點與可展開 Debug 資訊的前端介面 |

---

## 3. 核心計分與演算法重點

### 3.1 單頁計分與抗營銷純度公式（`WordCounter`）
1. **單詞次數與標題加權**：
   - 內文單一關鍵字上限 `COUNT_CAP = 10` 次；標題命中加計 `min(titleCount, 2) × weight × 3.0`。
   - 單一關鍵字（內文 + 標題）貢獻上限為 `±50.0`。
   - **查詢詞 5:1 上限**：使用者輸入詞彙的總計分次數不超過「預設正權重關鍵字內文次數 × 5」。
   - **主題詞 1:5 上限**：預設主題詞（`手機`、`手机`、`cellphone`、`phone`、`smartphone`）合計最多計 `max(5, 5 × 使用者查詢詞內文次數)` 次。
2. **正向總分軟上限（`MAX_POSITIVE_SCORE = 250.0`）**：
   $$P_{\text{eff}} = \min(P_{\text{raw}},\ 250) + 0.1 \times \max(0,\ P_{\text{raw}} - 250)$$
3. **營銷純度折扣（`marketingDiscount`）**：
   依頁面命中的負向關鍵詞種類數 $k$（如 `排行榜`、`好物推薦`、`酷澎`、`momo購物`、`攜碼`、`限量搶購`）按比例折扣正向總分：
   $$\text{discount} = \max(0.20,\ 1.0 - 0.15 \times k)$$
   $$\text{pageScore} = (P_{\text{eff}} \times \text{discount}) + N$$
   （其中 $N \le 0$ 為負向關鍵字扣分總和）

### 3.2 網站樹後序加總（`WebTree`）
- 最大深度 `SUBPAGE_MAX_DEPTH = 2`，每層扇出 `[2, 1]`，單站上限 `5` 頁。
- 第 $d$ 層節點分數乘以 $0.4^d$ 後，以後序遍歷由葉節點向上累加至根節點。

### 3.3 動態規劃 LCS（`OpenAiQueryService` & `LcsSuggester`）
- **Phase 1 查詢驗證**：計算 `LCS(原查詢, AI切詞拼接) / max(|原查詢|, |AI切詞拼接|)`，門檻 `2/3`。
- **Phase 4 相關詞推薦**：對前 10 名結果標題移除原查詢字詞（LCS 達詞長 `2/3` 換成隔字元 `｜`），再對不同網站標題兩兩計算最長共同子字串（至少出現在 3 個不同網站），不足 `6` 個時由前 3 名全文高頻詞補滿。

---

## 4. 目錄與執行方式

### 專案目錄
- `app/`：系統主程式、詞庫設定、單元／整合測試與前端靜態網頁
- `run.bat` / `run.sh`：Windows 與 macOS / Linux 一鍵啟動腳本
- `SERVER_ARCHITECTURE.md`：系統架構與演算法說明文件
- `tools/`：實測腳本與紀錄工具（`benchmark-4queries.ps1`、`ITERATION_GOAL.md`、`ITERATION_LOG.md`）

### 金鑰設定
複製 `app/src/main/resources/secrets.properties.example` 為 `app/src/main/resources/secrets.properties`（已列入 `.gitignore`）：
- `tavily.apiKey`：Tavily Search API 金鑰（Phase 2 搜尋必填）
- `openai.apiKey`：OpenAI API 金鑰（Phase 1 `gpt-4o-mini` 切詞與 3C 判斷，選填）

### 啟動指令
```powershell
# Windows（PowerShell）
cd C:\Users\holly\Desktop\DS_Group6\app
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run
```
```bash
# macOS / Linux
bash run.sh
```

---

## 5. 小組分工

| 成員 | 負責部分 | 對應模組 |
| :--- | :--- | :--- |
| **林宏歷** | 前端頁面與 Demo | `index.html`（排名結果、Phase 1～4 Debug 面板、2 層子網頁展開） |
| **李兆恩** | AI 前處理、搜尋來源與 API | `phase1/OpenAiQueryService`、`phase2/TavilySearchService`、`controller/SearchController` |
| **施舜寶** | 抓網頁與關鍵字詞庫 | `phase3/JsoupPageFetcher`、`phase3/WordCounter`、`config/KeywordCatalog`、`keywords.json` |
| **吳敘辰** | 資料結構與主流程 | `model/KeywordList`、`model/WebTree`、`model/MaxHeap`、`phase4/RankingService`、`phase4/LcsSuggester`、`service/SearchOrchestrator` |
