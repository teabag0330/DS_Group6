# Beat Google — 3C 資訊推薦系統（精簡整合版架構）

> 第六組｜李兆恩、施舜寶、吳敘辰、林宏歷  
> 主程式位置：`app/`（統一整合版 Spring Boot 網站專案，完整保留課堂資料結構與簡潔計分邏輯）

---

## 1. 系統目標與處理流程

平常搜尋手機、筆電時，前幾名常被購物清單、多產品排行榜（例如「10 大電競筆電推薦」）、公關新聞稿與導購農場文佔據；而搜尋跨領域關鍵字（例如「馬里亞納海溝」）時，一般搜尋引擎也不會優先帶出 3C 相關資訊（例如「OPPO 馬里亞納晶片」）。

本系統以**手寫課堂資料結構（`KeywordList`、`WebTree`、`MaxHeap`）**與 **DP 最長共同子字串（LCS）**為核心，搭配輕量 AI 切詞判斷、快速兩階段 3C 降級檢索，以及**正向總分壓縮上限＋營銷純度折扣演算法**，將真實使用心得與硬體規格評測推到最前面。

```
使用者輸入查詢（例：馬里亞納海溝 / 電競筆電推薦 / 清明上河圖）
   │
   ▼
Phase 1｜語言偵測 + OpenAI gpt-4o-mini（Gemini Flash-Lite 備援）切詞與 LCS 驗證
   ├── 1. Big5 / GB2312 / Latin 偵測語系（繁中 / 簡中 / 英文）
   ├── 2. 優先呼叫 OpenAI gpt-4o-mini（單次 3500ms 逾時保護），失敗或逾時自動切換 Gemini Flash-Lite
   ├── 3. 嚴格區分 3C／非 3C（如人名、地名、學校、動漫、畫作），並擷取 3C 撞名焦點 focus_term（如 馬里亞納）
   ├── 4. 字元級 LCS 相似度 >= 2/3（不足最多重試 2 次）
   └── 5. 總時間超過 aiTimeoutMs (7500ms) / 失敗 / 無金鑰 → 降級採用空白切詞
   │
   ▼
Phase 2 & 3｜快速兩階段 3C 降級檢索 + 兩層 WebTree 計分
   ├── overall_is_3c = true  → 直接搜尋（DIRECT_3C）
   ├── overall_is_3c = false → 快速兩階段降級：
   │     ├── Stage 1：先搜尋第 1 層「手機 / 手机 / cellphone」（若有 focus_term 則以其聚焦）
   │     │            純硬體 3C 詞 >= 3 種且純硬體分 >= 15.0 達 3 筆即提早中止
   │     └── Stage 2：若 Stage 1 未達標，平行發出「3C、科技、非科技」Tavily 搜尋並單輪計分
   ├── Virtual Threads 站點平行抓取；Jsoup 清除 <script>、<style>、<noscript>、<nav>、<footer>
   ├── 同次搜尋內遇到 HTTP 403 / 429 網域短路改用 snippet；單頁上限 512KB、連線/讀取 2s/3s
   ├── 第 0 層主頁成功且非多負向營銷頁時，在 SUBPAGE_BUDGET_MS (2800ms) 內爬取最多 2 層子網頁（扇出 2,1，單站最多 5 頁）
   └── WordCounter（indexOf 零 Regex 邊界比對 + KeywordList 單向 Linked List）單頁計分 + WebTree 後序深度衰減 0.4^depth
   │
   ▼
Phase 4｜手寫 MaxHeap Top-K + LCS 相關詞推薦 + Debug 拆解
   ├── MaxHeap（O(n) 建堆、O(k log n) extractMax）依 WebTree 總分取前 K 名（同分比 searchRank）
   ├── LcsSuggester（跨站標題最長共同子字串）為主、KeywordDeriver 內文高頻詞為輔產出相關詞
   └── 回傳結果與可展開的 Phase 1～4 Debug 面板
```

---

## 2. 架構模組與課堂資料結構

| 層級 | 檔案 | 職責（課堂解說重點） |
| :--- | :--- | :--- |
| **資料結構核心** | `app/.../model/Keyword.java`<br>`app/.../model/KeywordNode.java`<br>`app/.../model/KeywordList.java` | **【Phase 3 核心】手寫單向 Linked List**：依 `\|score\|` 插入排序儲存網頁命中關鍵字 |
| **多層網站樹** | `app/.../model/WebNode.java`<br>`app/.../model/WebTree.java` | **【Phase 3 核心】2 層多叉樹**：後序遍歷累加（套用 `0.4^depth` 深度衰減）、前序蒐集全文 |
| **最大堆積** | `app/.../model/MaxHeap.java` | **【Phase 4 核心】手寫完全二元最大堆積**：`heapifyUp` / `heapifyDown` / `extractMax` 取 Top-K |
| **共用設定與詞庫** | `app/.../config/QueryLanguage.java`<br>`app/.../config/KeywordCatalog.java`<br>`app/.../config/SearchProperties.java`<br>`app/.../resources/keywords.json` | 偵測繁中／簡中／英文，統一 JSON 管理三語詞庫、晶片詞、心得詞、主題詞與負向詞 |
| **Phase 1 前處理** | `app/.../phase1/GeminiQueryService.java` | OpenAI `gpt-4o-mini` + Gemini Flash-Lite 備援切詞、嚴格 3C 判斷、LCS 驗證與 7500ms 計時器 |
| **Phase 2 搜尋檢索** | `app/.../phase2/TavilySearchProvider.java` | 呼叫 Tavily Search API 取得候選網址並去除重複網址與重複標題 |
| **Phase 3 爬樹計分** | `app/.../phase3/PageFetcher.java`<br>`app/.../phase3/JsoupPageFetcher.java`<br>`app/.../phase3/WordCounter.java`<br>`app/.../phase3/SiteScoringService.java` | 清除頁首頁尾抓正文、403/429 短路、限時 2 層 BFS 爬樹、單頁上限與營銷折扣計分 |
| **Phase 4 排名推薦** | `app/.../phase4/RankingService.java`<br>`app/.../phase4/LcsSuggester.java`<br>`app/.../phase4/KeywordDeriver.java` | MaxHeap 取 Top-K、跨站標題 DP 最長共同子字串（LCS）推薦與內文高頻詞補位 |
| **總指揮與介面** | `app/.../service/SearchOrchestrator.java`<br>`app/.../controller/SearchController.java`<br>`app/.../resources/static/index.html` | 依序串起 Phase 1～4、Virtual Threads 兩階段降級、`/api/search` 介面與 Debug 面板 |

---

## 3. 單頁計分與抗營銷反超演算法

針對「**多產品推薦文（如『10 大電競筆電推薦』）同時命中大量正向規格詞，導致分數反超無營銷詞的真實心得**」問題，採用**「上限壓縮 + 營銷純度折扣」**：

1. **單詞與標題保護**：
   - 內文單一關鍵字最多計 `countCap = 10` 次；標題命中額外加計 `min(titleCount, 2) × weight × 3.0`；單一關鍵字得分上限 `±50.0`。
   - **5:1 搜尋字詞上限**：使用者查詢字詞的計分次數最多為「預設正權重關鍵字出現總次數 × 5」，防止非 3C 頁面靠重複搜尋字衝高分數。
   - **1:5 主題詞同義詞上限**：預設主題詞（如 `手機`、`手机`、`cellphone`、`phone`、`smartphone`）合計最多計 `max(5, 5 × 使用者查詢字詞內文次數)` 次，避免純手機廣告頁洗高分。
2. **正向總分軟上限壓縮（`maxPositiveScore = 250.0`）**：
   - 若單頁正向總分 $P_{\text{raw}} > 250$，超出部分壓縮為 `10%`：
     $$P_{\text{eff}} = \min(P_{\text{raw}}, 250) + 0.1 \times \max(0,\ P_{\text{raw}} - 250)$$
3. **營銷純度折扣（`marketingDiscount`）**：
   - 統計單頁命中負向營銷／農場／電商／通訊行關鍵詞的**種類數 $k$**（如 `排行榜`、`好物推薦`、`酷澎`、`momo購物`、`懶人包`、`攜碼`、`限量搶購`）：
     $$\text{discount} = \max(0.20,\ 1.0 - 0.15 \times k)$$
     $$\text{pageScore} = (P_{\text{eff}} \times \text{discount}) + N$$
     （其中 $N \le 0$ 為所有負向關鍵字扣分總和）

---

## 4. 目錄與執行方式

### 工作區目錄整理
- `app/`：正常 Demo 所需之完整程式碼、詞庫與前端頁面
- `run.bat` / `run.sh`：根目錄一鍵啟動捷徑（Windows 呼叫 `app\run.bat`；macOS / Linux 呼叫 `app/run.sh`）
- `SERVER_ARCHITECTURE.md`：本系統架構與演算法說明文件
- `tools/`：獨立存放測試與調校工具（含 `benchmark-4queries.ps1`、`ITERATION_GOAL.md`、`ITERATION_LOG.md`），與正式 Demo 分離

### 金鑰設定
複製 `app/src/main/resources/secrets.properties.example` 為 `app/src/main/resources/secrets.properties`（已列入 `.gitignore`）：
- `tavily.apiKey=...`（必填，Phase 2 搜尋來源）
- `openai.apiKey=...`（選填，Phase 1 主模型 `gpt-4o-mini`；未設定或失敗時可自動切換 Gemini，皆無則降級為空白切詞）
- `gemini.apiKey=...`（選填，Phase 1 備援模型 `gemini-flash-lite-latest`）

### Windows PowerShell 執行指令
```powershell
cd C:\Users\holly\Desktop\DS_Group6\app

# 執行單元與整合測試
.\mvnw.cmd test

# 啟動網站伺服器（瀏覽器開啟 http://localhost:8080/）
.\mvnw.cmd spring-boot:run
```

### macOS / Linux 執行指令
```bash
# 於專案根目錄直接啟動
bash run.sh
# 或先賦予執行權限後雙擊／執行：chmod +x run.sh app/run.sh app/mvnw && ./run.sh
```

---

## 5. 小組分工

| 成員 | 負責部分 | 對應模組 |
| :--- | :--- | :--- |
| **林宏歷** | 前端頁面與 Demo | `index.html`（排名結果、可展開 Phase 1～4 Debug 面板、2 層子網頁展開） |
| **李兆恩** | 搜尋來源、AI 與 API | `phase1/GeminiQueryService`（OpenAI + Gemini 備援）、`phase2/TavilySearchProvider`、`controller/SearchController` |
| **施舜寶** | 抓網頁與多語關鍵字詞庫 | `phase3/JsoupPageFetcher`、`phase3/WordCounter`、`config/QueryLanguage`、`keywords.json` |
| **吳敘辰** | 資料結構與主流程 | `model/KeywordList`、`model/WebTree`、`model/MaxHeap`、`phase4/RankingService`、`phase4/LcsSuggester`、`phase4/KeywordDeriver`、`service/SearchOrchestrator` |
