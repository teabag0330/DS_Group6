import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import model.Keyword;
import model.WebPage;
import service.GoogleSearch;
import service.SearchEngine;
import service.SearchService;
import service.TavilySearch;
import util.Config;
import util.KeywordLoader;

/**
 * 01 Main ｜ 程式入口（命令列版）
 * 讀取搜尋條件與三個關鍵字檔（keywords.txt、keywords_zh_cn.txt、keywords_en.txt），建立 SearchService，呼叫 search() 並在終端機顯示結果。
 *
 * 用法：java -cp out Main "搜尋字詞" [max=10] [topK=max]
 * （網頁版請用 ./run.sh 啟動 server.WebServer）
 */
public class Main {

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("用法：java -cp out Main \"搜尋字詞\" [max=10] [topK=max]");
            return;
        }
        String query = args[0];
        int max = args.length > 1 ? Integer.parseInt(args[1]) : 10;
        int topK = args.length > 2 ? Integer.parseInt(args[2]) : max;

        Config config = new Config(Path.of("secrets.properties"));
        SearchEngine engine;
        if (config.get("GOOGLE_API_KEY") != null && config.get("GOOGLE_CX") != null) {
            engine = new GoogleSearch(config.get("GOOGLE_API_KEY"), config.get("GOOGLE_CX"));
        } else if (config.get("TAVILY_API_KEY") != null) {
            engine = new TavilySearch(config.get("TAVILY_API_KEY"));
        } else {
            System.err.println("找不到搜尋 API 金鑰（GOOGLE_API_KEY + GOOGLE_CX 或 TAVILY_API_KEY）。");
            System.exit(1);
            return;
        }

        util.QueryLanguage lang = util.QueryLanguage.detect(query);
        List<Keyword> keys = KeywordLoader.loadAll(server.WebServer.KEYWORD_FILES); // 三種語言 + 共用，全部參考
        Path termFile = lang.topicFile();
        List<String> topic = Files.exists(termFile) ? KeywordLoader.loadTerms(termFile) : List.of();
        service.OpenAIDomainClassifier classifier = server.WebServer.createDomainClassifier(config);
        if (!topic.isEmpty() && classifier != null) {
            service.OpenAIDomainClassifier.Result domain = classifier.classify(query);
            if (domain != null) {
                System.out.println("AI 判斷" + (domain.is3c() ? "屬於" : "不屬於") + " 3C：" + domain.reason());
                if (domain.is3c()) topic = List.of();
            }
        }
        SearchService searchService = new SearchService(engine);
        System.out.printf("搜尋「%s」（%s，%s，關鍵字 %d 個）…%n%n",
                SearchService.withTopicTerms(query, topic), engine.name(), lang.label(), keys.size());

        List<WebPage> ranked = searchService.search(query, topic, keys, max, topK, KeywordLoader.loadAllTopicTerms());
        List<String> related = service.LcsSuggester.suggest(query, ranked);
        if (!related.isEmpty()) System.out.println("相關搜尋：" + String.join("、", related) + "\n");
        for (int i = 0; i < ranked.size(); i++) {
            WebPage p = ranked.get(i);
            System.out.printf("%2d. [總分 %.1f = 本頁 %.1f + 子網頁加權 %.1f]（原排名 #%d）%s%n    %s%n", i + 1,
                    p.getTotalScore(), p.getScore(), p.getTotalScore() - p.getScore(), p.getSearchRank(),
                    p.getName(), p.getUrl());
            if (p.getTree() != null && !p.getTree().getChildren().isEmpty()) {
                System.out.print(new model.WebTree(p.getTree()).toTreeString().indent(4));
            }
            if (!p.matchesQuery()) System.out.println("    ※ 未提及搜尋字詞");
            if (!p.isFetched()) System.out.println("    ※ 無法抓取網頁（" + p.getFetchError() + "），以摘要計分");
            if (!p.getKeywords().isEmpty()) System.out.println("    關鍵字：" + p.getKeywords());
        }
    }
}
