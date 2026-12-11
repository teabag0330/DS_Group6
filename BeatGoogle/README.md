# Beat Google — 以關鍵字權重排序的 3C 資訊搜尋

純 Java（JDK 21，無外部函式庫），使用 JDK 內建 `HttpServer`。
流程：**搜尋候選（Google / Tavily）→ 下載網頁與子網頁並依關鍵字權重計分 → MaxHeap 取 Top-K**。

關鍵字技巧、計分公式與 LCS 相關詞推薦，見 [DESIGN.md](DESIGN.md)。

## 啟動

1. 設定金鑰：複製 `secrets.properties.example` 為 `secrets.properties` 並填入（已列入 .gitignore），或設定環境變數
   - 有 `GOOGLE_API_KEY` + `GOOGLE_CX` 時用 Google，否則用 `TAVILY_API_KEY`
   - （選填）`OPENAI_API_KEY`、`OPENAI_MODEL`：AI 判斷使用者輸入是否屬於 3C
   - `PORT`：預設 8080
2. 網頁版：`./run.sh`
3. 命令列版：`javac -encoding UTF-8 -d out $(find src -name "*.java") && java -cp out Main "筆電 散熱" 10 5`
4. 自我測試（不需網路）：`./test.sh`

## 設定檔

| 檔案 | 內容 |
| --- | --- |
| `keywords.txt`、`keywords_zh_cn.txt`、`keywords_en.txt`、`keywords_common.txt` | 預設關鍵字與權重（繁中、簡中、英文、共用），每行 `關鍵字, 權重`，`#` 為註解 |
| `search_terms.txt`、`search_terms_zh_cn.txt`、`search_terms_en.txt` | 依使用者輸入語言加在查詢前面的主題詞 |
| `topic_synonyms.txt` | 主題詞的同義詞，計分時與主題詞一起受 1 : 5 上限限制 |
| `domain_prompt.txt` | AI 3C 判斷的角色與規則 |

以上檔案修改後不用重啟，下一次搜尋就會套用。

## API

| 路徑 | 說明 |
| :--- | :--- |
| `GET /` | 搜尋首頁 |
| `GET /api/keywords` | `{keywords:[{name,weight}]}`，四份關鍵字檔合併後的內容 |
| `GET /api/search?q=筆電&max=10&topK=5&topic=1` | 使用關鍵字檔的關鍵字；`topic=0` 不加主題詞 |
| `POST /api/search` | body：`{q, max, topK, topic, keywords:[{name,weight}]}`；省略 keywords 則用關鍵字檔 |

回傳：

```
{query, searchQuery, engine, elapsedMs, keywordCount, topK, language, related, is3c, domainReason,
 results:[{rank, searchRank, name, url, snippet,
           score, titleScore, totalScore, matchesQuery, fetched, fetchError,
           keywords:[{name, count, found, titleCount, weight, score}],
           children:[{name, url, score, nodeScore, children:[…]}]}]}
```

- `max` 1–30；`topK` 省略或 ≤0 時等於 max
- `score` 為本頁分數，`totalScore` 為含子網頁的總分（排名依據）
- 錯誤：`400` 參數錯誤、`405` 方法錯誤、`502` 搜尋 API 失敗，皆回傳 `{"error": "..."}`

## 結構

```
src/Main.java                          命令列程式入口
src/server/WebServer.java              HTTP 路由、JSON
src/service/SearchService.java         主流程：搜尋候選 → 計分（含子網頁）→ Top-K
src/service/SearchEngine.java          搜尋來源介面
src/service/GoogleSearch.java          Google Custom Search JSON API
src/service/TavilySearch.java          Tavily Search API
src/service/OpenAIDomainClassifier.java AI 判斷使用者輸入是否屬於 3C
src/service/SiteCrawler.java           子網頁爬蟲（每頁 5 個、最深 2 層）
src/service/LcsSuggester.java          LCS 相關詞推薦
src/service/WordCounter.java           下載 HTML、計算關鍵字出現次數
src/service/RankingService.java        Top-K 排名
src/model/WebPage.java                 本頁計分（5:1 上限、標題加權）與總分
src/model/WebTree.java                 網站樹（後序計分、前序輸出）
src/model/WebNode.java                 樹節點
src/model/Keyword.java                 [name, count, weight]
src/model/KeywordList.java             依 count、weight 排序的單向 Linked List
src/model/KeywordNode.java             Linked List 節點
src/model/MaxHeap.java                 最大堆積（依總分）
src/util/KeywordLoader.java            讀取並合併關鍵字檔、主題詞檔
src/util/QueryLanguage.java            判斷使用者輸入的語言
src/util/Config.java                   讀環境變數 / secrets.properties
src/util/Json.java                     極簡 JSON 解析與跳脫
static/index.html                      前端：搜尋、關鍵字權重面板、結果、子網頁樹、相關搜尋
test/SelfTest.java                     自我測試
```
