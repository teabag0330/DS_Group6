# Beat Google — 3C 資訊推薦系統

> 第六組｜李兆恩、施舜寶、吳敘辰、林宏歷  
> 專案位置：`app/`（Spring Boot 網站專案，沿用 `For_HW8/` 架構）

---

## 1. 這個專案在做什麼？

平常搜尋手機、筆電時，前幾名常被購物賣場、折扣廣告和業配文佔滿。這個系統會幫使用者把「有實質規格、散熱／續航測試、優缺點分析」的評測文排到前面，把「購物車、折扣碼、導購連結」的頁面扣分往後排，並在畫面上標出命中了哪些關鍵字、推薦相關搜尋詞。

### 整體處理流程

```
使用者輸入關鍵字（例如：筆電 散熱）
   │
   ▼
1. 取得候選網頁 ──▶ 呼叫 Tavily 搜尋（沒設金鑰時自動用內建假資料）
   │
   ▼
2. 下載與計分   ──▶ 抓每個網頁及最多 3 個同網站子頁面，去掉 HTML 標籤後統計關鍵字
   │                總分 = 自身頁面分數 + 子頁面分數（單一關鍵字最多算 10 次）
   ▼
3. 排名與衍生   ──▶ 取出分數前 K 名，並從高分文章挑出幾個常見 3C 詞當「相關推薦」
   │
   ▼
4. 回傳前端顯示 ──▶ 顯示名次、總分、命中的正負向關鍵字標籤與相關推薦按鈕
```

---

## 2. 專案目錄與主要檔案說明

主程式都在 `app/src/main/` 底下（原本的 `mvp/` 為先前驗證用的參考版，目前開發以 `app/` 為主）：

| 位置 | 檔案 / 資料夾 | 負責的事情 |
| :--- | :--- | :--- |
| **入口與設定** | `SearchApplication.java`<br>`config/`（`SearchProperties`、`KeywordCatalog`） | 啟動網站、讀取設定值與外部關鍵字／停用詞檔 |
| **對外 API** | `controller/SearchController.java` | 接收前端的 `/api/search?q=關鍵字` 請求、檢查有沒有漏填查詢字、回傳結果 |
| **搜尋來源** | `provider/TavilySearchProvider.java`<br>`provider/MockSearchProvider.java` | 透過 `SearchProvider` 介面切換：有設 Tavily 金鑰就上網查真實網頁，沒設金鑰就改用假資料 |
| **抓網頁與算分** | `service/JsoupPageFetcher.java`<br>`service/WordCounter.java` | 用 `Jsoup` 抓網頁純文字與同網站子連結；依詞庫計算每個關鍵字出現次數並加上「最多計 10 次」上限 |
| **網站樹、排名與衍生** | `service/SiteScoringService.java`（搭配 `model/WebTree`）<br>`service/RankingService.java`<br>`service/KeywordDeriver.java` | 把主頁跟子頁面組成樹加總分數；用 `PriorityQueue` 排出前 K 名；從高分文章找出相關詞 |
| **主流程串接** | `service/SearchOrchestrator.java` | 把上面「查網頁 → 平行抓頁算分 → 排名 → 產生相關詞」整條流程串起來 |
| **詞庫與前端** | `resources/keywords.json`（107 筆）<br>`resources/stopwords.txt`（77 筆）<br>`resources/static/index.html` | 放正負向 3C 關鍵字權重、要過濾的無意義停用詞，以及最基礎的搜尋網頁 |
| **自動化測試** | `src/test/java/com/example/search/`（3 個測試檔） | 驗證網頁清洗、子頁面加總、排名、API 正常與錯誤回應 |

---

## 3. 計分與關鍵字規則

- **關鍵字來源**：使用者的搜尋字（權重 `+8`）＋ `keywords.json` 裡的預設 3C 詞庫。
  - **加分項目**：散熱、續航、效能測試、優缺點、GB／Hz／mAh 等硬體規格。
  - **扣分項目**：加入購物車、折扣碼、限時搶購、聯盟行銷、點此購買等電商與導購詞。
- **防止灌水與誤判**：
  - 下載網頁時會先去掉 `<script>` 和 `<style>`，避免誤算 CSS 裡的 `mm` 或程式碼裡的英文字。
  - 短英文單位（如 `mm`、`Hz`、`Wh`、`RAM`）會檢查前後是不是英文字母，避免混入其他單字。
  - 每個關鍵字在同一頁**最多只算 10 次**，避免超長文章靠重複詞碾壓短而精準的評測。

---

## 4. 小組分工

| 成員 | 負責部分 | 要做的事 |
| :--- | :--- | :--- |
| **林宏歷** | 前端頁面與 Demo | 維護 `index.html` 畫面（排名、分數、正負關鍵字標籤、相關詞點擊）與期末簡報 |
| **李兆恩** | 搜尋來源與 API | 維護 `TavilySearchProvider`、`MockSearchProvider`、`SearchController` 與金鑰設定 |
| **施舜寶** | 抓網頁與關鍵字詞庫 | 維護 `JsoupPageFetcher`、`WordCounter`，以及調校 `keywords.json` 關鍵字與權重 |
| **吳敘辰** | 網站樹、排名與衍生詞 | 維護 `WebTree` 子網頁加總、`RankingService` 排名、`KeywordDeriver` 與主流程串接 |

---

## 5. 怎麼設定與執行（在 `app/` 資料夾）

### 設定 Tavily 金鑰（沒設定也可以跑，會自動用假資料）
- 方法一：複製 `app/src/main/resources/secrets.properties.example` 成 `secrets.properties`（不會上傳 Git），填入 `tavily.apiKey=你的金鑰`。
- 方法二：直接設定環境變數 `TAVILY_API_KEY`。

### 執行測試與啟動網站
> 本機如果預設 `JAVA_HOME` 不是 JDK 21，執行前先切一下版本：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'

# 跑測試
.\mvnw.cmd test

# 開啟網站（打開瀏覽器前往 http://localhost:8080/）
.\mvnw.cmd spring-boot:run
```

---

## 6. 目前進度與待辦

- **已完成**：`app/` 後端流程、基礎 `index.html` 與 6 項自動化測試（目前全數通過，Mock 模式驗證完成）。
- **待處理**：
  1. 依實測結果繼續補充 `keywords.json` 和 `stopwords.txt`。
  2. 有需要時再把 `index.html` 介面美化與調整手機版排版。
