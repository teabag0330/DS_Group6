# Beat Google — 3C 資訊推薦系統：Java Server 架構

> 第六組｜李兆恩 113306012、施舜寶 114306060、吳敘辰 114306085、林宏歷 115306077
> 文件依據：《資料結構.docx》（系統設計）、《資料結構（考試內容）-2.docx》（目標、預設關鍵字、課堂 Stage）

---

## 1. 專案摘要

### 1.1 要解決的問題
消費者查詢手機、筆電等 3C 產品時，搜尋結果雖然含有輸入的關鍵字，卻常混雜**廣告、行銷文案**，以及**只提到相關詞彙、沒有實質資訊**的網頁，使用者要花很多時間自己篩選。

### 1.2 專案目標
1. 搜尋結果要符合使用者輸入的關鍵字與真正關注的需求。
2. 過濾（降低排名）廣告、促銷文案與缺乏實質內容的網頁。
3. 排名只依「內容與需求的相關程度」，不因付費贊助提高順位。
4. 顯示每個網頁的主要匹配關鍵字，讓使用者看得懂「為什麼推薦這篇」。

### 1.3 核心做法
1. 以 Google 搜尋結果作為**候選網頁**來源。
2. 下載每個網頁（及其子網頁）的文字內容。
3. 用自製資料結構管理關鍵字與分數：
   - **KeywordList**（單向 Linked List）：記錄每個網頁中各關鍵字的 `[name, count, weight]`
   - **WebTree / WebNode**（樹）：網站 = 根網頁 + 子網頁，後序走訪累積分數
   - **MaxHeap**（最大堆積）：從所有候選中取出 Top-K
4. 分數公式：`score = Σ (count × weight)`，正向關鍵字加分、負向關鍵字扣分。
5. 除了使用者輸入的關鍵字，系統內建一組 **3C 預設關鍵字**，即使使用者搜尋較冷門的字，結果仍會偏向有實質 3C 資訊的網頁。

### 1.4 預設關鍵字與權重

| 類別 | 權重 | 關鍵字 |
| :--- | :---: | :--- |
| 關注面向 | **+5** | 續航、散熱、重量、RAM、儲存空間、NAND flash |
| 測試資訊 | **+3** | 續航測試、效能測試、溫度測試 |
| 比較資訊 | **+5** | 規格比較、優缺點、使用心得 |
| 參數 | **+2** | GB、inch、mAh、UFS、eMMC、ppi、Hz、mm |
| 交易引導 | **−2** | 加入購物車、領取優惠券 |
| 促銷資訊 | **−2** | 限時優惠、折扣碼、立即下單 |

### 1.5 課堂 Stage 對應

| Stage | 內容 | 對應元件 |
| :--- | :--- | :--- |
| 1 | Rank web pages by keywords | `WordCounter`、`Keyword`、`KeywordList`、`WebPage.calculateScore()` |
| 2 | Rank web sites by keywords | `WebTree`、`WebNode`（子網頁分數累加到網站） |
| 3 | Re-rank Google web sites by keywords | `GoogleSearch` → `SearchService` → `RankingService` / `MaxHeap` |
| 4 | Derive relative keywords by top-ranked web sites | ⚠️ 目前設計**尚無對應類別**（見第 8 節建議） |
| 5 | Webrize your search engine | `WebServer` + 前端 `index.html` |
| 6 | Mobilize your search engine | 前端 RWD／手機 App（挑戰項目） |

### 1.6 分工

| 成員 | 負責範圍 |
| :--- | :--- |
| A 林宏歷 | 前端 / Demo |
| B 李兆恩 | Google API / WebServer |
| C 施舜寶 | KeywordList / WordCounter / WebPage |
| D 吳敘辰 | MaxHeap / RankingService / WebTree |

---

## 2. 整體架構

```
┌──────────────┐  HTTP GET /api/search?q=...   ┌──────────────────────────────┐
│  Browser     │ ────────────────────────────▶ │ WebServer (JDK HttpServer)   │
│  index.html  │ ◀──────────────────────────── │  - serveIndex()              │
└──────────────┘        JSON 排行榜            │  - handleSearch()            │
                                               └──────────────┬───────────────┘
                                                              │ search(query, keys, maxResults, topK)
                                                              ▼
                                               ┌──────────────────────────────┐
                                               │ SearchService（主流程控制）   │
                                               └──┬───────────┬────────────┬──┘
                                    ①取得候選     │  ②逐頁計分 │   ③Top-K   │
                                                  ▼           ▼            ▼
                                        ┌────────────┐ ┌───────────┐ ┌────────────────┐
                                        │GoogleSearch│ │ WebPage   │ │ RankingService │
                                        │ (API Key)  │ │  ├WordCounter│ │   └ MaxHeap    │
                                        └────────────┘ │  └KeywordList│ └────────────────┘
                                                       │     └KeywordNode
                                                       │  (WebTree / WebNode 管理子網頁)
                                                       └───────────┘
```

### 2.1 一次搜尋的處理流程

1. 使用者在前端輸入查詢字串（例：`筆電 散熱`），送出 `GET /api/search?q=筆電%20散熱&topK=10`。
2. `WebServer.handleSearch()` 解析參數 → 組出 `List<Keyword> keys`（使用者關鍵字 + 預設 3C 關鍵字）。
3. `SearchService.search()`：
   1. `GoogleSearch.search(query, maxResults)` → 取得 `List<WebPage>`（只有 url、name）。
   2. 對每個 `WebPage` 呼叫 `calculateScore(keys)`：
      - `WordCounter.load()` 下載 HTML
      - 對每個 key 執行 `count(name)`，建立 `Keyword(name, count, weight)` 加入 `KeywordList`
      - `score = keywords.outputScore()`
   3. （Stage 2）若有子網頁，用 `WebTree.calculateScores(keys)` 後序走訪，以根節點的 `nodeScore` 作為網站分數。
   4. `RankingService.rank(pages, topK)` → `new MaxHeap(pages)`，`extractMax()` 最多 K 次。
4. `WebServer` 把結果轉成 JSON 回傳，前端顯示排行榜與匹配關鍵字。

---

## 3. 建議的目錄結構

```
src/main/java/
├── server/
│   └── WebServer.java
├── app/
│   └── Main.java              # CLI 版入口（不開伺服器時測試用）
├── service/
│   ├── SearchService.java
│   ├── GoogleSearch.java
│   └── RankingService.java
├── model/
│   ├── WebPage.java
│   ├── WordCounter.java
│   ├── Keyword.java
│   ├── KeywordList.java
│   └── KeywordNode.java
└── structure/
    ├── MaxHeap.java
    ├── WebTree.java
    └── WebNode.java
src/main/resources/static/
└── index.html
```

---

## 4. Server 層：`WebServer`

**用途**：瀏覽器與 Java 搜尋系統之間的橋樑，處理 HTTP 請求、參數轉換與 JSON 回應。使用 JDK 內建 `com.sun.net.httpserver.HttpServer`，不需額外框架。

| Field | 型別 | 說明 |
| :--- | :--- | :--- |
| `searchService` | `SearchService` | 收到查詢時呼叫 `search()` |
| `server` | `HttpServer` | 綁定 port、接收瀏覽器請求 |

| Method | 說明 |
| :--- | :--- |
| `main(String[] args)` | 伺服器版程式進入點；建立 `WebServer` 並呼叫 `start(8080)` |
| `start(int port)` | `HttpServer.create()`、註冊 `/` 與 `/api/search` 兩個 context、`server.start()` |
| `serveIndex(HttpExchange ex)` | 回傳 `index.html`（`Content-Type: text/html; charset=UTF-8`） |
| `handleSearch(HttpExchange ex)` | 解析 query string → 呼叫 `searchService.search()` → 輸出 JSON |

### 4.1 骨架

```java
public class WebServer {
    private final SearchService searchService;
    private HttpServer server;

    public WebServer(SearchService searchService) {
        this.searchService = searchService;
    }

    public static void main(String[] args) throws IOException {
        String apiKey = System.getenv("GOOGLE_API_KEY");   // 不寫死在原始碼
        String cx     = System.getenv("GOOGLE_CX");
        SearchService service = new SearchService(new GoogleSearch(apiKey, cx), new RankingService());
        new WebServer(service).start(8080);
    }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", this::serveIndex);
        server.createContext("/api/search", this::handleSearch);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
    }

    private void serveIndex(HttpExchange ex) throws IOException { /* 讀 static/index.html 回傳 */ }

    private void handleSearch(HttpExchange ex) throws IOException {
        // 1. 只接受 GET，其他回 405
        // 2. 解析 q（必填，空白回 400）、topK（預設 10）
        // 3. keys = 使用者關鍵字 + DefaultKeywords
        // 4. List<WebPage> result = searchService.search(q, keys, 10, topK);
        // 5. 轉 JSON，Content-Type: application/json; charset=UTF-8，回 200
        // 6. 例外時回 500 + {"error": "..."}
    }
}
```

### 4.2 API 規格

**`GET /`** → 回傳前端首頁。

**`GET /api/search`**

| 參數 | 必填 | 預設 | 說明 |
| :--- | :---: | :---: | :--- |
| `q` | ✅ | — | 搜尋字串（URL encoded，UTF-8） |
| `topK` | | 10 | 回傳前幾名 |

回應範例（200）：

```json
{
  "query": "筆電 散熱",
  "results": [
    {
      "rank": 1,
      "name": "2026 輕薄筆電散熱實測",
      "url": "https://example.com/...",
      "score": 87.0,
      "keywords": [
        { "name": "散熱",     "count": 9, "weight": 5.0 },
        { "name": "溫度測試", "count": 4, "weight": 3.0 },
        { "name": "折扣碼",   "count": 1, "weight": -2.0 }
      ]
    }
  ]
}
```

錯誤回應：`400 {"error":"missing q"}`、`405`、`500 {"error":"..."}`。

---

## 5. 後端類別

### 5.1 `Main` — CLI 入口
不開伺服器時用來測試：初始化 `SearchService`、從終端讀取搜尋條件、呼叫 `search()`、印出結果。

### 5.2 `SearchService` — 主流程控制

| Field | 型別 |
| :--- | :--- |
| `googleSearch` | `GoogleSearch` |
| `rankingService` | `RankingService` |

```java
public List<WebPage> search(String query, List<Keyword> keys, int maxResults, int topK) {
    List<WebPage> pages = googleSearch.search(query, maxResults);
    for (WebPage p : pages) {
        try { p.calculateScore(keys); }
        catch (IOException e) { /* 抓不到的網頁：score 設 0 或直接排除 */ }
    }
    return rankingService.rank(pages, topK);
}
```

### 5.3 `GoogleSearch` — 取得候選

| Field | 型別 | 說明 |
| :--- | :--- | :--- |
| `apiKey` | `String` | 從環境變數／設定檔載入 |

`search(String query, int limit): List<WebPage>` — 呼叫搜尋 API，把每筆結果的 `link`、`title` 轉成 `new WebPage(url, name)`。

### 5.4 `WebPage` — 網頁分析核心

| Field | 型別 | 說明 |
| :--- | :--- | :--- |
| `url` | `String` | 網址 |
| `name` | `String` | 搜尋結果標題 |
| `counter` | `WordCounter` | 此頁的計數器 |
| `keywords` | `KeywordList` | 此頁的關鍵字匹配紀錄 |
| `score` | `double` | 加權總分 |

| Method | 說明 |
| :--- | :--- |
| `calculateScore(List<Keyword> keys)` | 對每個 key 計數 → 建立 `Keyword(name, count, weight)` 加入 `keywords` → `score = Σ count × weight` |
| `getScore()` | 給 `MaxHeap` 比較 |
| `getHtml()` | 經 `WordCounter` 取得 HTML |
| `getKeywords()` | 回傳 `KeywordList`（前端顯示推薦原因） |

### 5.5 `WordCounter` — 文字計數

| Field | 型別 |
| :--- | :--- |
| `url` | `String` |
| `html` | `String`（快取，只下載一次） |

| Method | 說明 |
| :--- | :--- |
| `load()` | 下載 HTML；處理逾時、非 200、編碼（UTF-8 / Big5） |
| `count(String keyword)` | 不分大小寫的子字串計數 |
| `getHtml()` | 回傳已保存的 HTML |

### 5.6 `Keyword` / `KeywordList` / `KeywordNode`

- `Keyword`：`[name, count, weight]`，`getScore() = count × weight`，`toString()` 依 HW4 格式。
- `KeywordNode`：`data: Keyword`、`next: KeywordNode`。
- `KeywordList`：自製單向 Linked List，依 **count 遞增 → weight 遞增 → 插入順序** 排序；提供 `add`、`outputIndex/Count/Has/Name/FirstN`、`outputScore`、`deleteIndex/Count/Has/Name/FirstN`（沿用 HW4 規則，越界回報 `InvalidOperation`、找不到回報 `NotFound`）。

### 5.7 `RankingService` / `MaxHeap` — Top-K 排名

```java
public List<WebPage> rank(List<WebPage> pages, int topK) {
    MaxHeap heap = new MaxHeap(pages);          // O(n) bottom-up 建堆
    List<WebPage> result = new ArrayList<>();
    for (int i = 0; i < topK && !heap.isEmpty(); i++)
        result.add(heap.extractMax());          // 每次 O(log n)
    return result;                              // 總計 O(n + K log n)
}
```

`MaxHeap` 以 `ArrayList<WebPage>` 表示完全二元樹：父 `(i-1)/2`、左子 `2i+1`、右子 `2i+2`；方法包含 `insert`、`extractMax`、`peek`、`isEmpty`、`size`、`heapifyUp`、`heapifyDown`、`swap`。

### 5.8 `WebTree` / `WebNode` — 網站樹（Stage 2）

- `WebNode`：`parent`、`children: List<WebNode>`、`webPage`、`nodeScore`；`addChild(child)` 同時設定 `child.parent = this`。
- `WebTree`：`root`；`calculateScores(keys)` 用**後序**走訪（先算子節點，再算自己：`nodeScore = 自身 score + Σ 子節點 nodeScore`）；`printTree()` 用**前序**依深度縮排輸出。

---

## 6. 計分範例

網頁 HTML 中：散熱 ×9（+5）、溫度測試 ×4（+3）、GB ×6（+2）、折扣碼 ×1（−2）

```
score = 9×5 + 4×3 + 6×2 + 1×(−2) = 45 + 12 + 12 − 2 = 67
```

---

## 7. 設定與執行

| 項目 | 方式 |
| :--- | :--- |
| API Key | 環境變數 `GOOGLE_API_KEY`、`GOOGLE_CX`（勿 commit 進 git） |
| Port | 預設 `8080` |
| 啟動 | `javac -d out $(find src -name "*.java") && java -cp out server.WebServer` |
| 測試 | 瀏覽器開 `http://localhost:8080/`，或 `curl "http://localhost:8080/api/search?q=筆電"` |

---

## 8. 檢查原始設計時發現、需要小組確認的地方

1. **Stage 2 子網頁從哪裡來？** 文件有 `WebTree` / `WebNode`，但 `SearchService.search()` 的流程沒有用到它，也沒有類別負責「從網頁抓出子連結」。建議：在 `WebPage` 或新增 `LinkExtractor` 從 HTML 取出 `<a href>`（同網域、限前 N 個），由 `SearchService` 為每個候選建立 `WebTree`，排名時用根的 `nodeScore`。
2. **Stage 4（衍生相關關鍵字）沒有對應類別。** 建議新增 `KeywordDeriver`：從 Top-K 網頁中統計高頻詞（扣除停用詞），回傳給前端當「相關搜尋」。
3. **`WordCounter.count()` 在「原始 HTML」上計數** 會把 `<script>`、`<style>`、標籤屬性也算進去（例如 CSS 的 `px`、`mm`、`Hz` 很容易誤中）。建議 `load()` 後先去除標籤，只對純文字計數。
4. **兩個 `main`**：`Main.main()`（CLI）與 `WebServer.main()`（伺服器）並存，需要說清楚 Demo 用哪一個；建議 Demo 以 `WebServer` 為主。
5. **搜尋 API 不一致**：文件寫 Google，但 repo 中 `For_HW8` 是 Spring Boot + Tavily。期末要用 Google Custom Search 還是沿用 Tavily、用 JDK HttpServer 還是 Spring Boot，需要統一。本文件依 docx 採 **JDK HttpServer + Google**。
6. **效能**：10 個候選 × 每頁多個子網頁，逐一下載會很慢。建議 `SearchService` 用 `ExecutorService` 平行下載，並為 `load()` 設定連線/讀取逾時（例如 5 秒）。
7. **分數正規化**：長文章天生 count 較多，可能壓過短而精準的文章。可考慮之後加入「依文字長度正規化」或對單一關鍵字的 count 設上限。
8. **成員名字**：README 寫「李宏歷」，docx 寫「林宏歷」，請確認。
