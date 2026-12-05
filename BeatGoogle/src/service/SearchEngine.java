package service;

import java.io.IOException;
import java.util.List;
import model.WebPage;

/** 候選網頁來源。GoogleSearch 與 TavilySearch 都實作此介面，可互相替換。 */
public interface SearchEngine {

    /** 依搜尋字串取得最多 limit 筆候選網頁（只含 url、標題、摘要，尚未計分） */
    List<WebPage> search(String query, int limit) throws IOException, InterruptedException;

    /** 顯示用名稱 */
    String name();
}
