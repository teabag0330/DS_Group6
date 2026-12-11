package server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import model.Keyword;
import model.WebPage;
import service.GoogleSearch;
import service.SearchEngine;
import service.SearchService;
import service.TavilySearch;
import util.Config;
import util.Json;
import service.LcsSuggester;
import service.OpenAIDomainClassifier;
import util.KeywordLoader;
import util.QueryLanguage;

/**
 * 瀏覽器與 Java 搜尋系統之間的橋樑（JDK 內建 HttpServer）。
 *   GET  /              → static/index.html
 *   GET  /api/keywords  → 三個關鍵字檔（繁中、簡中、英文）合併後的預設關鍵字與權重
 *   GET  /api/search    → 參數 q（必填）、max（預設 10，上限 30）、topK（預設 = max）、topic（0 = 不加主題詞）
 *   POST /api/search    → JSON {q, max, topK, topic, keywords:[{name, weight}]}；keywords 省略時使用預設關鍵字
 *   搜尋前會把 search_terms.txt 的主題詞（如「3C」）放在查詢前面，topic=false 可關閉
 */
public class WebServer {

    private static final Path STATIC_DIR = Path.of("static");
    private static final int DEFAULT_MAX = 10;
    private static final int LIMIT_MAX = 30;
    /** 預設關鍵字檔：繁中、簡中、英文三個版本 + 共用檔，依序合併；搜尋時再依查詢語言篩選 */
    public static final List<Path> KEYWORD_FILES = List.of(
            QueryLanguage.ZH_TW.file(), QueryLanguage.ZH_CN.file(), QueryLanguage.EN.file(), QueryLanguage.COMMON_FILE);
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final int MAX_KEYWORDS = 1000;
    private static final int MAX_KEYWORD_LENGTH = 50;

    private final SearchService searchService;
    private final List<Path> keywordFiles;
    private OpenAIDomainClassifier domainClassifier; // null 表示沒有設定 OpenAI，一律加主題詞
    private HttpServer server;

    public WebServer(SearchService searchService) {
        this(searchService, KEYWORD_FILES);
    }

    public WebServer(SearchService searchService, Path keywordFile) {
        this(searchService, List.of(keywordFile));
    }

    public WebServer(SearchService searchService, List<Path> keywordFiles) {
        this.searchService = searchService;
        this.keywordFiles = List.copyOf(keywordFiles);
    }

    /** 設定 AI 3C 判斷；null 表示不使用 */
    public WebServer withDomainClassifier(OpenAIDomainClassifier classifier) {
        this.domainClassifier = classifier;
        return this;
    }

    /** 有 OPENAI_API_KEY 才建立 3C 判斷器；模型用 OPENAI_MODEL，未設定時用 gpt-4o-mini */
    public static OpenAIDomainClassifier createDomainClassifier(Config config) {
        String key = config.get("OPENAI_API_KEY");
        if (key == null || key.isBlank()) return null;
        String model = config.get("OPENAI_MODEL");
        return new OpenAIDomainClassifier(key, model == null || model.isBlank() ? "gpt-4o-mini" : model);
    }

    public static void main(String[] args) throws IOException {
        Config config = new Config(Path.of("secrets.properties"));
        SearchEngine engine = createEngine(config);
        if (engine == null) {
            System.err.println("找不到搜尋 API 金鑰。請設定 GOOGLE_API_KEY + GOOGLE_CX，或 TAVILY_API_KEY"
                    + "（環境變數或 secrets.properties，可參考 secrets.properties.example）。");
            System.exit(1);
        }
        int port = config.getInt("PORT", 8080);
        OpenAIDomainClassifier classifier = createDomainClassifier(config);
        new WebServer(new SearchService(engine)).withDomainClassifier(classifier).start(port);
        System.out.println("搜尋來源：" + engine.name());
        System.out.println("AI 3C 判斷：" + (classifier == null ? "未設定 OPENAI_API_KEY，一律加主題詞" : classifier.model()));
        try {
            System.out.println("預設關鍵字：" + KeywordLoader.loadAll(KEYWORD_FILES).size() + " 個（" + KEYWORD_FILES + "）");
        } catch (IOException e) {
            System.err.println("警告：無法讀取 " + KEYWORD_FILES + "，搜尋時需由前端提供關鍵字");
        }
        System.out.println("伺服器已啟動：http://localhost:" + port + "/");
    }

    /** 有 Google 金鑰就用 Google，否則用 Tavily；都沒有則回傳 null */
    private static SearchEngine createEngine(Config config) {
        String googleKey = config.get("GOOGLE_API_KEY");
        String googleCx = config.get("GOOGLE_CX");
        if (googleKey != null && googleCx != null) return new GoogleSearch(googleKey, googleCx);
        String tavilyKey = config.get("TAVILY_API_KEY");
        if (tavilyKey != null) return new TavilySearch(tavilyKey);
        return null;
    }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", this::serveIndex);
        server.createContext("/api/search", this::handleSearch);
        server.createContext("/api/keywords", this::handleKeywords);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
    }

    public void stop() {
        if (server != null) server.stop(0);
    }

    // ---- Handlers ----

    private void serveIndex(HttpExchange ex) throws IOException {
        try (ex) {
            if (!"GET".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain; charset=UTF-8", "Method Not Allowed");
                return;
            }
            String path = ex.getRequestURI().getPath();
            if (!path.equals("/") && !path.equals("/index.html")) {
                send(ex, 404, "text/plain; charset=UTF-8", "Not Found");
                return;
            }
            Path file = STATIC_DIR.resolve("index.html");
            if (!Files.exists(file)) {
                send(ex, 500, "text/plain; charset=UTF-8", "找不到 static/index.html");
                return;
            }
            send(ex, 200, "text/html; charset=UTF-8", Files.readString(file, StandardCharsets.UTF_8));
        }
    }

    private void handleKeywords(HttpExchange ex) throws IOException {
        try (ex) {
            if (!"GET".equals(ex.getRequestMethod())) {
                sendError(ex, 405, "只接受 GET 請求");
                return;
            }
            List<Keyword> keys;
            try {
                keys = defaultKeywords();
            } catch (IOException e) {
                sendError(ex, 500, "無法讀取關鍵字檔 " + keywordFiles + "：" + e.getMessage());
                return;
            }
            StringBuilder json = new StringBuilder("{\"keywords\":[");
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) json.append(',');
                json.append("{\"name\":").append(Json.quote(keys.get(i).getName()))
                        .append(",\"weight\":").append(Json.number(keys.get(i).getWeight()))
                        .append('}');
            }
            send(ex, 200, "application/json; charset=UTF-8", json.append("]}").toString());
        }
    }

    private void handleSearch(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod();
            SearchRequest req;
            try {
                if ("GET".equals(method)) {
                    Map<String, String> params = parseQuery(ex.getRequestURI().getRawQuery());
                    req = new SearchRequest(params.getOrDefault("q", ""),
                            parseIntOr(params.get("max"), DEFAULT_MAX),
                            parseIntOr(params.get("topK"), -1),
                            !"0".equals(params.get("topic")) && !"false".equals(params.get("topic")),
                            null);
                } else if ("POST".equals(method)) {
                    req = parseSearchBody(ex.getRequestBody());
                } else {
                    sendError(ex, 405, "只接受 GET 或 POST 請求");
                    return;
                }
            } catch (IllegalArgumentException e) {
                sendError(ex, 400, e.getMessage());
                return;
            }

            String q = req.query.trim();
            if (q.isEmpty()) {
                sendError(ex, 400, "請輸入搜尋字詞");
                return;
            }
            int max = Math.max(1, Math.min(req.max, LIMIT_MAX));
            int topK = req.topK <= 0 ? max : Math.min(req.topK, max);

            List<Keyword> keys = req.keywords;
            if (keys == null) {
                try {
                    keys = defaultKeywords();
                } catch (IOException e) {
                    sendError(ex, 500, "無法讀取關鍵字檔 " + keywordFiles + "：" + e.getMessage());
                    return;
                }
            }

            // 預設關鍵字：繁中、簡中、英文三份 + 共用，不論使用者輸入什麼語言都全部參考
            // 使用者輸入的語言只用來決定主題詞（手機／手机／cellphone）
            QueryLanguage lang = QueryLanguage.detect(q);

            List<String> topic = req.topic ? topicTerms(lang) : List.<String>of();

            // AI 判斷是否屬於 3C：是 → 不加主題詞；否或判斷失敗 → 照常加
            OpenAIDomainClassifier.Result domain = null;
            if (!topic.isEmpty() && domainClassifier != null) {
                domain = domainClassifier.classify(q);
                if (domain != null && domain.is3c()) topic = List.of();
            }
            String searchQuery = SearchService.withTopicTerms(q, topic);

            long t0 = System.currentTimeMillis();
            List<WebPage> pages;
            try {
                pages = searchService.search(q, topic, keys, max, topK, KeywordLoader.loadAllTopicTerms());
            } catch (IOException e) {
                sendError(ex, 502, "搜尋服務暫時無法使用：" + e.getMessage());
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                sendError(ex, 503, "搜尋被中斷");
                return;
            } catch (RuntimeException e) {
                sendError(ex, 500, "伺服器錯誤：" + e.getMessage());
                return;
            }
            long elapsed = System.currentTimeMillis() - t0;

            // LCS 相關詞推薦（從前 10 名的標題）
            List<String> related = LcsSuggester.suggest(q, pages);
            StringBuilder relatedJson = new StringBuilder("[");
            for (int i = 0; i < related.size(); i++) {
                if (i > 0) relatedJson.append(',');
                relatedJson.append(Json.quote(related.get(i)));
            }
            relatedJson.append(']');

            StringBuilder json = new StringBuilder()
                    .append("{\"query\":").append(Json.quote(q))
                    .append(",\"searchQuery\":").append(Json.quote(searchQuery))
                    .append(",\"engine\":").append(Json.quote(searchService.engineName()))
                    .append(",\"elapsedMs\":").append(elapsed)
                    .append(",\"keywordCount\":").append(keys.size())
                    .append(",\"language\":").append(Json.quote(lang.label()))
                    .append(",\"related\":").append(relatedJson)
                    .append(",\"is3c\":").append(domain == null ? "null" : String.valueOf(domain.is3c()))
                    .append(",\"domainReason\":").append(Json.quote(domain == null ? null : domain.reason()))
                    .append(",\"topK\":").append(topK)
                    .append(",\"results\":[");
            for (int i = 0; i < pages.size(); i++) {
                if (i > 0) json.append(',');
                json.append(pages.get(i).toJson(i + 1));
            }
            json.append("]}");

            System.out.printf("搜尋「%s」→ %d 筆（%s，關鍵字 %d 個%s），%d ms%n",
                    searchQuery, pages.size(), lang.label(), keys.size(),
                    domain == null ? "" : "，AI 判斷" + (domain.is3c() ? "屬於" : "不屬於") + " 3C：" + domain.reason(),
                    elapsed);
            send(ex, 200, "application/json; charset=UTF-8", json.toString());
        }
    }

    /** 每次都重新讀檔，修改三個關鍵字檔後不用重啟伺服器 */
    private List<Keyword> defaultKeywords() throws IOException {
        return KeywordLoader.loadAll(keywordFiles);
    }

    /** 主題詞檔不存在或讀取失敗時視為沒有主題詞 */
    private List<String> topicTerms(QueryLanguage lang) {
        Path file = lang.topicFile();
        try {
            return Files.exists(file) ? KeywordLoader.loadTerms(file) : List.of();
        } catch (IOException e) {
            System.err.println("無法讀取 " + file + "：" + e.getMessage());
            return List.of();
        }
    }

    private record SearchRequest(String query, int max, int topK, boolean topic, List<Keyword> keywords) {}

    /** 解析 POST JSON：{q, max, topK, keywords:[{name, weight}]} */
    private static SearchRequest parseSearchBody(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) throw new IllegalArgumentException("請求內容過大");
        Object parsed;
        try {
            parsed = Json.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("JSON 格式錯誤");
        }
        if (!(parsed instanceof Map<?, ?> body)) throw new IllegalArgumentException("請求內容必須是 JSON 物件");

        String q = body.get("q") instanceof String s ? s : "";
        int max = body.get("max") instanceof Double d ? d.intValue() : DEFAULT_MAX;
        int topK = body.get("topK") instanceof Double d ? d.intValue() : -1;
        boolean topic = !(body.get("topic") instanceof Boolean b) || b;

        List<Keyword> keys = null;
        Object kw = body.get("keywords");
        if (kw != null) {
            if (!(kw instanceof List<?> list)) throw new IllegalArgumentException("keywords 必須是陣列");
            if (list.size() > MAX_KEYWORDS) throw new IllegalArgumentException("關鍵字最多 " + MAX_KEYWORDS + " 個");
            keys = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> item)
                        || !(item.get("name") instanceof String name)
                        || !(item.get("weight") instanceof Double weight)) {
                    throw new IllegalArgumentException("每個關鍵字需包含 name（字串）與 weight（數字）");
                }
                name = name.strip();
                if (name.isEmpty()) continue;
                if (name.length() > MAX_KEYWORD_LENGTH) throw new IllegalArgumentException("關鍵字過長：" + name);
                if (!Double.isFinite(weight)) throw new IllegalArgumentException("權重無效：" + name);
                if (seen.add(name.toLowerCase(Locale.ROOT))) keys.add(new Keyword(name, weight));
            }
        }
        return new SearchRequest(q, max, topK, topic, keys);
    }

    // ---- 工具方法 ----

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return map;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                map.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // 格式錯誤的參數直接略過
            }
        }
        return map;
    }

    private static int parseIntOr(String s, int fallback) {
        if (s == null) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        send(ex, status, "application/json; charset=UTF-8", "{\"error\":" + Json.quote(message) + "}");
    }

    private static void send(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
