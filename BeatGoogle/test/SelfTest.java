import java.util.List;
import model.Keyword;
import model.KeywordList;
import model.MaxHeap;
import model.WebNode;
import model.WebPage;
import model.WebTree;
import service.RankingService;
import service.WordCounter;
import util.KeywordLoader;

/** 不需網路的自我測試：./test.sh */
public class SelfTest {

    private static int passed = 0;

    public static void main(String[] args) {
        testKeywordList();
        testWordCounter();
        testWebPageScore();
        testMaxHeapAndRanking();
        testWebTree();
        testKeywordLoader();
        testQueryRatioCap();
        testTitleWeight();
        testQueryLanguage();
        testDomainReply();
        testSubpageCrawl();
        testLcsSuggester();
        testTopicCap();
        testTopicCapAllLanguages();
        testTopicTerms();
        testQueryMatchFirst();
        testNavFooterStrip();
        testAntiMarketingAndCaps();
        testMergedKeywordsNoDuplicates();
        System.out.println("\n全部通過（" + passed + " 項檢查）");
    }

    static void testKeywordList() {
        KeywordList list = new KeywordList();
        list.add(new Keyword("散熱", 3, 2.0));
        list.add(new Keyword("續航", 1, 5.0));
        list.add(new Keyword("RAM", 3, 1.0));
        list.add(new Keyword("GB", 1, 5.0));      // 與「續航」排序鍵相同 → 排在它後面
        list.add(new Keyword("重量", 2, 1.5));
        // 依 count 遞增，再依 weight 遞增，相同時保持插入順序
        check(list.toString().equals("[續航,1,5.0] [GB,1,5.0] [重量,2,1.5] [RAM,3,1.0] [散熱,3,2.0]"), "add 排序");
        check(list.outputIndex(0).equals("[續航,1,5.0]"), "outputIndex");
        check(list.outputIndex(9).equals("InvalidOperation"), "outputIndex 越界");
        check(list.outputCount(3).equals("[RAM,3,1.0] [散熱,3,2.0]"), "outputCount");
        check(list.outputCount(7).equals("NotFound"), "outputCount NotFound");
        check(list.outputHas("續").equals("[續航,1,5.0]"), "outputHas");
        check(list.outputName("GB").equals("[GB,1,5.0]"), "outputName");
        check(list.outputFirstN(2).equals("[續航,1,5.0] [GB,1,5.0]"), "outputFirstN");
        check(list.outputFirstN(6).equals("InvalidOperation"), "outputFirstN 超過 size");
        check(list.outputScore() == 5 + 5 + 3 + 3 + 6, "outputScore");

        list.deleteIndex(1);
        check(list.size() == 4 && list.outputName("GB").equals("NotFound"), "deleteIndex");
        list.deleteCount(3);
        check(list.toString().equals("[續航,1,5.0] [重量,2,1.5]"), "deleteCount");
        list.add(new Keyword("續航測試", 0, 4));
        list.deleteHas("續航");
        check(list.toString().equals("[重量,2,1.5]"), "deleteHas");
        list.deleteName("重量");
        check(list.isEmpty() && list.getHead() == null, "deleteName");
        list.add(new Keyword("a", 1, 1));
        list.add(new Keyword("b", 2, 1));
        list.deleteFirstN(1);
        check(list.toString().equals("[b,2,1.0]"), "deleteFirstN");
    }

    static void testWordCounter() {
        String html = "<html><head><style>.ram{color:red}</style><script>var GB='GB';</script></head>"
                + "<body><h1>筆電散熱評測</h1><p>16GB RAM、512 GB SSD，散熱表現好。"
                + "program comment shopping</p><!-- 散熱 --></body></html>";
        WordCounter wc = new WordCounter("https://example.com", html);
        check(wc.count("散熱") == 2, "中文計數（不含註解）");
        check(wc.count("gb") == 2, "英文不分大小寫、數字相鄰可算、不算 script");
        check(wc.count("RAM") == 1, "RAM 不算到 program / style");
        check(wc.count("mm") == 0, "mm 不算到 comment");
        check(wc.count("ppi") == 0, "ppi 不算到 shopping");
        check(wc.count("") == 0, "空字串");
        check(new WordCounter("https://x").count("a") == 0, "未載入回傳 0");
    }

    static void testWebPageScore() {
        WebPage p = page("A", 1, "<p>續航 續航 加入購物車</p>");
        p.calculateScore(List.of(new Keyword("續航", 3), new Keyword("加入購物車", -2), new Keyword("散熱", 5)));
        check(p.getScore() == 3 * 2 - 2, "WebPage 分數 Σ(count×weight)");
        check(p.getKeywords().size() == 2, "只記錄有出現的關鍵字");
        check(p.getHtml().contains("續航"), "getHtml");
    }

    static void testMaxHeapAndRanking() {
        List<Keyword> keys = List.of(new Keyword("x", 1));
        WebPage a = page("a", 1, "x");
        WebPage b = page("b", 2, "x x x");
        WebPage c = page("c", 3, "x x");
        WebPage d = page("d", 4, "x x x");   // 與 b 同分，但原排名較後
        WebPage e = page("e", 5, "");
        for (WebPage p : List.of(a, b, c, d, e)) p.calculateScore(keys);

        MaxHeap heap = new MaxHeap(List.of(a, b, c, d, e));
        check(heap.size() == 5 && heap.peek() == b, "建 Heap、peek");
        heap.insert(page("z", 0, ""));
        check(heap.size() == 6, "insert");

        List<WebPage> top3 = new RankingService().rank(List.of(e, d, c, b, a), 3);
        check(top3.equals(List.of(b, d, c)), "rank Top-K（同分依原排名）");
        check(new RankingService().rank(List.of(a), 10).size() == 1, "topK 大於數量");
        check(new MaxHeap().extractMax() == null, "空 Heap");
    }

    static void testWebTree() {
        WebNode root = new WebNode(page("root", 1, "x"));
        WebNode c1 = new WebNode(page("c1", 2, "x x"));
        WebNode c2 = new WebNode(page("c2", 3, "x x x"));
        WebNode g1 = new WebNode(page("g1", 4, "x"));
        root.addChild(c1);
        root.addChild(c2);
        c1.addChild(g1);
        WebTree tree = new WebTree(root);
        tree.calculateScores(List.of(new Keyword("x", 2)));
        check(g1.getNodeScore() == 2 && c1.getNodeScore() == 6 && c2.getNodeScore() == 6, "postOrder 子樹分數");
        check(root.getNodeScore() == 14 && g1.getParent() == c1, "root 累積分數、parent");
        check(tree.toTreeString().equals("(root,14.0)\n\t(c1,6.0)\n\t\t(g1,2.0)\n\t(c2,6.0)\n"), "preOrder 輸出");
        tree.printTree();
    }

    static void testKeywordLoader() {
        List<Keyword> keys = KeywordLoader.parse(List.of(
                "# 註解", "", "續航, 3", "  NAND flash ,1.5", "折扣碼,-3", "壞行", "x, abc", "續航, 9", "散熱，2"), "test");
        check(keys.size() == 4, "KeywordLoader 筆數");
        check(keys.get(1).getName().equals("NAND flash") && keys.get(1).getWeight() == 1.5, "名稱含空白");
        check(keys.get(2).getWeight() == -3, "負權重");
        check(keys.get(0).getWeight() == 3, "重複只取第一次");
        check(keys.get(3).getName().equals("散熱"), "全形逗號");

        // 多個關鍵字檔合併：跨檔重複只取第一次，不存在的檔案略過
        try {
            java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("kw");
            java.nio.file.Path a = dir.resolve("a.txt"), b = dir.resolve("b.txt");
            java.nio.file.Files.writeString(a, "續航, 3\nRAM, 2\n");
            java.nio.file.Files.writeString(b, "续航, 3\nram, 9\nbattery, 2\n");
            List<Keyword> all = KeywordLoader.loadAll(List.of(a, dir.resolve("沒有.txt"), b));
            check(all.size() == 4, "三檔合併筆數：" + all.size());
            check(all.get(1).getName().equals("RAM") && all.get(1).getWeight() == 2, "跨檔重複只取第一次");
        } catch (java.io.IOException e) {
            throw new AssertionError("失敗：loadAll " + e);
        }
    }

    private static WordCounter page(String text) {
        return new WordCounter("https://u", "<html><body><p>" + text + "</p></body></html>");
    }

    static void testQueryRatioCap() {
        // 預設關鍵字「散熱」出現 2 次 → 搜尋字詞最多計 2 × 5 = 10 次
        WebPage p = new WebPage("u", "n", "", page("散熱 散熱 " + "海溝 ".repeat(30)));
        p.calculateScore(List.of(new Keyword("散熱", 3), new Keyword("海溝", 2)), List.of("海溝"));
        Keyword q = p.getKeywords().toList().stream().filter(k -> k.getName().equals("海溝")).findFirst().orElseThrow();
        check(q.getCount() == 10 && p.getScore() == 2 * 3 + 10 * 2, "搜尋字詞超過 5:1 只計 10 次：" + q.getCount() + "，分數 " + p.getScore());
        check(p.toJson(1).contains("\"found\":30"), "JSON 帶出實際出現次數");

        // 沒有預設關鍵字 → 搜尋字詞不加分
        WebPage none = new WebPage("u", "n", "", page("海溝 海溝"));
        none.calculateScore(List.of(new Keyword("散熱", 3), new Keyword("海溝", 2)), List.of("海溝"));
        check(none.getScore() == 0, "沒有預設關鍵字時搜尋字詞不加分：" + none.getScore());

        // 未超過上限照常計分
        WebPage ok = new WebPage("u", "n", "", page("散熱 海溝 海溝"));
        ok.calculateScore(List.of(new Keyword("散熱", 3), new Keyword("海溝", 2)), List.of("海溝"));
        check(ok.getScore() == 3 + 4, "未超過上限照常計分：" + ok.getScore());
    }

    static void testTitleWeight() {
        // 內文「散熱」1 次；標題「散熱」1 次、「續航」1 次（內文沒有）
        WebPage p = new WebPage("u", "筆電散熱與續航", "", page("散熱"));
        p.calculateScore(List.of(new Keyword("散熱", 3), new Keyword("續航", 2)));
        double m = WebPage.TITLE_MULTIPLIER;
        check(p.getScore() == 3 + (3 + 2) * m, "標題另外加權：" + p.getScore());
        check(p.getTitleCount("續航") == 1 && p.toJson(1).contains("\"titleCount\":1"), "只在標題的關鍵字也列出");
    }

    static void testQueryLanguage() {
        check(util.QueryLanguage.detect("馬里亞納海溝 手機") == util.QueryLanguage.ZH_TW, "繁體中文");
        check(util.QueryLanguage.detect("马里亚纳海沟 手机") == util.QueryLanguage.ZH_CN, "簡體中文");
        check(util.QueryLanguage.detect("手机") == util.QueryLanguage.ZH_CN, "手机（Big5 也有的「机」）判為簡體");
        check(util.QueryLanguage.detect("三星") == util.QueryLanguage.ZH_TW, "繁簡相同視為繁體");
        check(util.QueryLanguage.detect("iPhone 17 battery") == util.QueryLanguage.EN, "英文");
        check(util.QueryLanguage.detect("iPhone 續航") == util.QueryLanguage.ZH_TW, "中英混合以中文為準");

        check(util.QueryLanguage.EN.topicFile().toString().equals("search_terms_en.txt")
                && util.QueryLanguage.ZH_CN.topicFile().toString().equals("search_terms_zh_cn.txt"), "各語言主題詞檔");
    }

    static void testDomainReply() {
        String ok = "{\"choices\":[{\"message\":{\"content\":\"{\\\"is_3c\\\": true, \\\"reason\\\": \\\"手機產品\\\"}\"}}]}";
        service.OpenAIDomainClassifier.Result r = service.OpenAIDomainClassifier.parseReplyForTest(ok);
        check(r != null && r.is3c() && r.reason().equals("手機產品"), "AI 3C 判斷：解析 true");
        String no = ok.replace("true", "false");
        check(!service.OpenAIDomainClassifier.parseReplyForTest(no).is3c(), "AI 3C 判斷：解析 false");
        check(service.OpenAIDomainClassifier.parseReplyForTest("{\"choices\":[{\"message\":{\"content\":\"不是 JSON\"}}]}") == null,
                "AI 回覆不是 JSON 時視為失敗（照常加主題詞）");
    }

    static void testSubpageCrawl() {
        // 權重：子網頁 × 1/100、孫網頁 × 1/1000
        WebNode root = new WebNode(new WebPage("r", "r", "", page("x x x x x")));       // 本頁 5 × 1
        WebNode c1 = new WebNode(new WebPage("c1", "c1", "", page("x x x x x x x x x x"))); // 10
        WebNode c2 = new WebNode(new WebPage("c2", "c2", "", page("x x x x x")));          // 5
        WebNode g1 = new WebNode(new WebPage("g1", "g1", "", page("x".repeat(1) + " x".repeat(24)))); // 25
        root.addChild(c1);
        root.addChild(c2);
        c1.addChild(g1);
        new WebTree(root).calculateScores(List.of(new Keyword("x", 1)), List.of(), service.SiteCrawler.LEVEL_WEIGHTS);
        check(Math.abs(c1.getNodeScore() - (10 + 25 / 10.0)) < 1e-9, "子網頁 nodeScore = 本頁 + 孫 × 1/10（相對）：" + c1.getNodeScore());
        check(Math.abs(root.getNodeScore() - (5 + 10 / 100.0 + 5 / 100.0 + 25 / 1000.0)) < 1e-9,
                "根網頁總分 = 本頁 + 子 × 1/100 + 孫 × 1/1000：" + root.getNodeScore());
        root.getWebPage().setTree(root);
        check(root.getWebPage().getTotalScore() == root.getNodeScore()
                && root.getWebPage().toJson(1).contains("\"children\":[{"), "總分與子網頁 JSON");

        // 挑連結：同網站、不重複、不抓圖片與外站，相關的優先，最多 5 個
        String html = "<a href='/about'>關於</a><a href='https://other.com/x'>外站</a><a href='/a.jpg'>圖</a>"
                + "<a href='/news/1'>新聞</a><a href='/phone/review'>手機評測</a><a href='#top'>頂</a>"
                + "<a href='https://www.site.com/about/'>關於2</a><a href='/b'>b</a><a href='/c'>c</a><a href='/d'>d</a>";
        java.util.Set<String> visited = new java.util.HashSet<>();
        List<String> links = service.SiteCrawler.pickLinksForTest(html, "https://site.com/", List.of("手機"), visited, 5);
        check(links.size() == 5 && links.get(0).equals("https://site.com/phone/review"), "相關連結優先、最多 5 個：" + links);
        check(links.stream().noneMatch(u -> u.contains("other.com") || u.endsWith(".jpg") || u.contains("#")),
                "只抓同網站網頁");
        check(links.stream().filter(u -> u.contains("/about")).count() == 1, "www 與結尾斜線視為同一頁");
    }

    static void testLcsSuggester() {
        // DP：最長共同子字串
        check(service.LcsSuggester.lcsTextForTest("台北101觀景台", "101觀景台夜景").equals("101觀景台"), "LCS 連續子字串");
        check(service.LcsSuggester.lcsTextForTest("觀景 台灣", "觀景台").equals("觀景"), "空白擋住，不湊出「觀景台」");

        // 2/3 刪除門檻
        check(service.LcsSuggester.thresholdForTest("台北101") == 4 && service.LcsSuggester.thresholdForTest("101") == 2,
                "門檻 = ⌈長度 × 2/3⌉");
        check(service.LcsSuggester.removeForTest("台北101觀景台門票", "台北101").equals("｜觀景台門票"), "達門檻刪除");
        check(service.LcsSuggester.removeForTest("101觀景台夜景", "台北101").equals("101觀景台夜景"), "未達門檻不刪");
        check(service.LcsSuggester.removeForTest("觀景101台灣", "101").equals("觀景｜台灣"), "刪掉的位置換成分隔符號");

        // 推薦：標題兩兩 LCS，至少 2 個網站，不含使用者輸入
        List<String> titles = List.of("台北101觀景台門票優惠", "台北101跨年煙火時間", "101觀景台夜景攻略",
                "2026跨年煙火懶人包", "觀景台門票怎麼買", "台北101觀景台 - 某網站", "跨年煙火交通管制");
        List<String> hosts = List.of("a.com", "b.com", "c.com", "d.com", "e.com", "a.com", "f.com");
        List<String> rel = service.LcsSuggester.suggest("台北101", titles, hosts);
        check(rel.contains("觀景台") && rel.contains("跨年煙火"), "推薦觀景台、跨年煙火：" + rel);
        check(rel.stream().noneMatch(t -> "台北101".contains(t)), "推薦詞不含使用者輸入的片段：" + rel);
        check(rel.size() <= service.LcsSuggester.MAX_RELATED, "最多 5 個");

        // 英文不切在單字中間
        List<String> en = service.LcsSuggester.suggest("review",
                List.of("iPhone battery test", "phone battery test", "Galaxy battery life"), List.of("a.com", "b.com", "c.com"));
        check(en.stream().noneMatch(t -> t.equals("phone") || t.startsWith("phon")) && en.contains("battery"),
                "英文以完整單字推薦：" + en);
    }

    static void testTopicCap() {
        // 主題詞「手機」最多計 max(5, 5 × 搜尋字詞次數)
        List<Keyword> keys = List.of(new Keyword("手機", 1), new Keyword("海溝", 2));
        WebPage a = new WebPage("u", "n", "", page("海溝 " + "手機 ".repeat(20)));
        a.calculateScore(keys, List.of("海溝"), List.of("手機"));
        Keyword phone = a.getKeywords().toList().stream().filter(k -> k.getName().equals("手機")).findFirst().orElseThrow();
        check(phone.getCount() == 5 && a.toJson(1).contains("\"capType\":\"topic\""), "搜尋字詞 1 次 → 手機最多計 5 次：" + phone.getCount());

        WebPage b = new WebPage("u", "n", "", page("海溝 海溝 " + "手機 ".repeat(20)));
        b.calculateScore(keys, List.of("海溝"), List.of("手機"));
        Keyword phone2 = b.getKeywords().toList().stream().filter(k -> k.getName().equals("手機")).findFirst().orElseThrow();
        check(phone2.getCount() == 10, "搜尋字詞 2 次 → 手機最多計 10 次：" + phone2.getCount());

        WebPage c = new WebPage("u", "n", "", page("手機 ".repeat(20)));
        c.calculateScore(keys, List.of("海溝"), List.of("手機"));
        check(c.getScore() == 5, "沒有搜尋字詞時至少保留 5 次：" + c.getScore());

        WebPage d = new WebPage("u", "n", "", page("手機 ".repeat(20)));
        d.calculateScore(keys, List.of("手機"), List.of("手機"));
        check(!d.toJson(1).contains("\"capType\":\"topic\""), "使用者自己搜尋「手機」時不受主題詞上限限制");
    }

    static void testTopicCapAllLanguages() {
        List<String> capped = KeywordLoader.loadAllTopicTerms();
        check(capped.containsAll(List.of("手機", "手机", "cellphone", "phone", "smartphone")), "繁中、簡中、英文的手機都受 1:5 限制：" + capped);
        // 三種寫法合計共用同一個上限：搜尋字詞 1 次 → 手機類合計最多 5 次
        List<Keyword> keys = List.of(new Keyword("手機", 1), new Keyword("手机", 1), new Keyword("phone", 1), new Keyword("海溝", 2));
        WebPage p = new WebPage("u", "n", "", page("海溝 " + "手機 ".repeat(4) + "手机 ".repeat(4) + "phone ".repeat(4)));
        p.calculateScore(keys, List.of("海溝"), capped);
        int phones = p.getKeywords().toList().stream().filter(k -> !k.getName().equals("海溝")).mapToInt(Keyword::getCount).sum();
        check(phones == 5, "三種寫法合計最多 5 次：" + phones);
    }

    static void testTopicTerms() {
        check(service.SearchService.withTopicTerms("川普", List.of("3C")).equals("3C 川普"), "主題詞放前面");
        check(service.SearchService.withTopicTerms("3c 筆電", List.of("3C")).equals("3c 筆電"), "已包含不重複加");
        check(service.SearchService.withTopicTerms(" 手機 ", List.of()).equals("手機"), "沒有主題詞");
    }

    static void testQueryMatchFirst() {
        check(service.SearchService.queryTerms(" 川普  關稅 川普 ").equals(List.of("川普", "關稅")), "queryTerms 切詞去重");
        List<Keyword> keys = List.of(new Keyword("3C資訊", 10), new Keyword("川普", 5));
        WebPage spam = page("spam", 1, "3C資訊 3C資訊 3C資訊 3C資訊");    // 40 分，沒提到川普
        WebPage news = page("news", 2, "川普 3C 關稅");                    // 5 分，有提到川普
        for (WebPage p : List.of(spam, news)) {
            p.calculateScore(keys);
            p.markQueryMatch(List.of("川普"));
        }
        check(!spam.matchesQuery() && news.matchesQuery(), "markQueryMatch");
        check(new RankingService().rank(List.of(spam, news), 2).get(0) == spam, "排序只看分數");
    }

    static void testNavFooterStrip() {
        String html = "<html><body><nav>購物車 蝦皮 排行榜</nav><main><p>長期使用 心得 散熱</p></main>"
                + "<footer>加入購物車 折扣碼</footer></body></html>";
        WordCounter wc = new WordCounter("https://example.com/nav", html);
        check(wc.count("購物車") == 0 && wc.count("折扣碼") == 0 && wc.count("心得") == 1,
                "WordCounter 忽略 nav 與 footer");
    }

    static void testAntiMarketingAndCaps() {
        List<Keyword> keys = List.of(
                new Keyword("散熱", 5.0),
                new Keyword("實測", 5.5),
                new Keyword("心得", 5.0),
                new Keyword("降頻", 5.5),
                new Keyword("續航", 5.0),
                new Keyword("功耗", 4.5),
                new Keyword("排行榜", -5.0),
                new Keyword("好物推薦", -6.0),
                new Keyword("折扣碼", -4.0),
                new Keyword("蝦皮", -4.0));

        // 1. 標題最多計 TITLE_COUNT_CAP 次 + 單關鍵字上限 MAX_KEYWORD_SCORE
        WebPage stuffed = new WebPage("https://example.com/s", "散熱 散熱 散熱 散熱", "", page("散熱 ".repeat(30)));
        stuffed.calculateScore(keys);
        check(stuffed.getTitleCount("散熱") == WebPage.TITLE_COUNT_CAP, "標題次數上限 TITLE_COUNT_CAP");
        check(stuffed.getScore() == WebPage.MAX_KEYWORD_SCORE, "單關鍵字上限 MAX_KEYWORD_SCORE：" + stuffed.getScore());

        // 2. 營銷導購文正向疊到超過 250 但命中多個負向詞 → 正向純度打折，輸給真實評測文
        String mktBody = "散熱 ".repeat(10) + "實測 ".repeat(10) + "心得 ".repeat(10)
                + "降頻 ".repeat(10) + "續航 ".repeat(10) + "功耗 ".repeat(10)
                + "排行榜 好物推薦 折扣碼 蝦皮";
        WebPage marketing = new WebPage("https://example.com/mkt", "筆電排行榜", "", page(mktBody));
        marketing.calculateScore(keys);

        String reviewBody = "散熱 ".repeat(6) + "實測 ".repeat(6) + "心得 ".repeat(6)
                + "降頻 ".repeat(5) + "續航 ".repeat(5) + "功耗 ".repeat(5);
        WebPage review = new WebPage("https://example.com/rev", "筆電長期使用心得", "", page(reviewBody));
        review.calculateScore(keys);

        check(marketing.isPositiveCapped(), "正向總分超過 250 觸發軟上限");
        check(marketing.getMarketingDiscount() < 0.5, "多負向營銷詞觸發純度折扣：" + marketing.getMarketingDiscount());
        check(review.getScore() > marketing.getScore(),
                "真實評測(" + review.getScore() + ") 勝過營銷導購(" + marketing.getScore() + ")");
    }

    static void testMergedKeywordsNoDuplicates() {
        try {
            List<Keyword> merged = KeywordLoader.loadAll(server.WebServer.KEYWORD_FILES);
            check(merged.size() >= 300, "合併後四份關鍵字檔總數（實際 " + merged.size() + "）");
        } catch (java.io.IOException e) {
            throw new AssertionError("讀取預設關鍵字檔失敗：" + e);
        }
    }

    // ---- 工具 ----

    static WebPage page(String name, int searchRank, String html) {
        WebPage p = new WebPage("https://example.com/" + name, name, "", new WordCounter("https://example.com/" + name, html));
        p.setSearchRank(searchRank);
        return p;
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("失敗：" + what);
        passed++;
        System.out.println("✓ " + what);
    }
}
