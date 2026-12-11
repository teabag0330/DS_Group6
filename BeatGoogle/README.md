# Beat Google — 以關鍵字權重排序的 3C 資訊搜尋

純 Java（JDK 21，無外部函式庫），使用 JDK 內建 `HttpServer`。
流程：**搜尋候選（Google / Tavily）→ 下載網頁並依關鍵字權重計分 → MaxHeap 取 Top-K**。

## 啟動

1. 設定金鑰（擇一）：
   - 複製 `secrets.properties.example` 為 `secrets.properties` 並填入金鑰（已列入 .gitignore）
   - 或設定環境變數：`export TAVILY_API_KEY=...`
   - 有 `GOOGLE_API_KEY` + `GOOGLE_CX` 時用 Google，否則用 Tavily
2. 網頁版：`./run.sh`，開啟 <http://localhost:8080/>
3. 命令列版：`javac -encoding UTF-8 -d out $(find src -name "*.java") && java -cp out Main "筆電 散熱" 10 5`
4. 自我測試（不需網路）：`./test.sh`

## 關鍵字設定：`keywords*.txt`

`keywords.txt`（繁體中文）、`keywords_zh_cn.txt`（簡體中文）、`keywords_en.txt`（英文）、`keywords_common.txt`（不分語言：英文術語、品牌、繁簡相同的詞）。
不論使用者輸入什麼語言，計分時四份關鍵字檔全部參考（網頁上自己加的關鍵字也一併使用）。
送給搜尋引擎的主題詞也依語言切換：`search_terms.txt`（手機）、`search_terms_zh_cn.txt`（手机）、`search_terms_en.txt`（cellphone）。
若 `secrets.properties` 有 `OPENAI_API_KEY`，搜尋前會先用 AI（`OPENAI_MODEL`）判斷使用者輸入是否屬於 3C：屬於 → 不加主題詞；不屬於或判斷失敗 → 照常加。判斷規則在 `domain_prompt.txt`。
語言判斷：簡體字多於繁體字 → 簡體中文；有其他漢字 → 繁體中文；只有英文字母 → 英文。
不同檔案間重複的關鍵字只採用最先讀到的設定。每行 `關鍵字, 權重`，`#` 開頭為註解。正數加分、負數扣分。

```
散熱, 3
續航測試, 4
加入購物車, -3
```

- 修改後**不用重啟**，下一次搜尋就會套用（伺服器每次搜尋重新讀檔）
- 英文不分大小寫，且只比對完整單字（`RAM` 不會算到 `program`）
- 網頁上的「關鍵字權重設定」面板可以臨時調整，存在瀏覽器 localStorage；按「重設為預設」回到三個關鍵字檔的內容

## 子網頁

每個搜尋結果（根網頁）抓得到時，會再往下爬同網站的子網頁，建成 WebTree：
- 每個網頁最多 5 個子網頁、最深 2 層（連結文字或網址含搜尋字詞／關鍵字的優先）
- 總分 = 本頁 + 子網頁分數 × 1/100 + 孫網頁分數 × 1/1000，排名依總分
- 每層最多等 10 秒，來不及的子網頁略過
- 設定在 `src/service/SiteCrawler.java`：`MAX_CHILDREN`、`MAX_DEPTH`、`LEVEL_WEIGHTS`、`LEVEL_TIMEOUT_SECONDS`

## 計分方式

- `WordCounter` 下載 HTML，去掉 `<script>`、`<style>`、註解與標籤後，計算每個關鍵字出現次數
- 網頁分數 = Σ(count × weight)（`KeywordList.outputScore()`）
- 網頁抓不到時（403、逾時、非 HTML），改用搜尋結果的標題 + 摘要計分，前端會標示
- 同分時依原搜尋引擎名次排序

## API

| 路徑 | 說明 |
| :--- | :--- |
| `GET /` | 搜尋首頁 |
| `GET /api/keywords` | `{keywords:[{name,weight}]}`，即三個關鍵字檔合併後的內容 |
| `GET /api/search?q=筆電&max=10&topK=5` | 使用三個關鍵字檔的關鍵字 |
| `POST /api/search` | body：`{q, max, topK, keywords:[{name,weight}]}`；省略 keywords 則用三個關鍵字檔 |

回傳：`{query, engine, elapsedMs, keywordCount, topK, results:[{rank, searchRank, name, url, snippet, score, fetched, fetchError, keywords:[{name,count,weight,score}]}]}`
`max` 1–30；`topK` 省略或 ≤0 時等於 max。
錯誤：`400` 參數錯誤、`405` 方法錯誤、`502` 搜尋 API 失敗，皆回傳 `{"error": "..."}`。

## 結構（對應資料結構說明書）

```
keywords.txt                     預設關鍵字與權重：繁體中文（可自行新增）
keywords_zh_cn.txt               預設關鍵字與權重：簡體中文
keywords_en.txt                  預設關鍵字與權重：英文
keywords_common.txt              預設關鍵字與權重：不分語言（每次都用）
src/util/QueryLanguage.java      判斷搜尋字詞的語言（繁中／簡中／英文）
src/service/SiteCrawler.java     子網頁爬蟲（每頁 5 個、最深 2 層）
src/Main.java                    01 命令列程式入口
src/server/WebServer.java        前後端橋樑：HTTP 路由、JSON
src/service/SearchService.java   02 主流程：搜尋候選 → 計分 → Top-K
src/service/SearchEngine.java     搜尋來源介面
src/service/GoogleSearch.java    03 Google Custom Search JSON API
src/service/TavilySearch.java     Tavily Search API（替代來源）
src/model/WebPage.java           04 網頁分析核心（calculateScore）
src/service/WordCounter.java     05 下載 HTML、計算字串出現次數
src/model/Keyword.java           06 [name,count,weight]
src/model/KeywordList.java       07 依 count、weight 排序的單向 Linked List
src/model/KeywordNode.java       08 Linked List 節點
src/service/RankingService.java  09 Top-K 排名
src/model/MaxHeap.java           10 最大堆積
src/model/WebTree.java           網站樹（後序計分、前序輸出）
src/model/WebNode.java           樹節點
src/util/KeywordLoader.java      讀取關鍵字檔（可合併多個）
src/util/Config.java             讀環境變數 / secrets.properties
src/util/Json.java               極簡 JSON 解析與跳脫
static/index.html                前端：搜尋、關鍵字權重面板、結果與匹配關鍵字
test/SelfTest.java               自我測試
```
