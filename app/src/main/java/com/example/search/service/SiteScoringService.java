package com.example.search.service;

import com.example.search.config.SearchProperties;
import com.example.search.model.KeywordDefinition;
import com.example.search.model.KeywordMatch;
import com.example.search.model.SearchCandidate;
import com.example.search.model.WebNode;
import com.example.search.model.WebPageResult;
import com.example.search.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Builds and scores a Stage 2 {@link WebTree} (root page + same-domain child pages).
 */
@Service
public class SiteScoringService {
    private final PageFetcher pageFetcher;
    private final WordCounter wordCounter;
    private final SearchProperties properties;

    public SiteScoringService(PageFetcher pageFetcher, WordCounter wordCounter, SearchProperties properties) {
        this.pageFetcher = pageFetcher;
        this.wordCounter = wordCounter;
        this.properties = properties;
    }

    public WebTree buildAndScoreSite(SearchCandidate candidate, List<KeywordDefinition> keywords) {
        PageFetcher.FetchedPage rootFetched = pageFetcher.fetch(
                candidate.url(),
                candidate.title(),
                candidate.snippet(),
                properties.subpageMaxCount()
        );
        WebPageResult rootResult = scoreSinglePage(
                candidate.url(),
                candidate.title(),
                candidate.snippet(),
                rootFetched.plainText(),
                keywords
        );
        WebNode rootNode = new WebNode(rootResult);

        for (String childUrl : rootFetched.sameDomainChildUrls()) {
            PageFetcher.FetchedPage childFetched = pageFetcher.fetch(childUrl, childUrl, "", 0);
            if (!childFetched.plainText().isBlank()) {
                WebPageResult childResult = scoreSinglePage(
                        childUrl,
                        childFetched.title(),
                        "",
                        childFetched.plainText(),
                        keywords
                );
                rootNode.addChild(new WebNode(childResult));
            }
        }

        WebTree tree = new WebTree(rootNode);
        tree.calculatePostOrderScore();
        return tree;
    }

    private WebPageResult scoreSinglePage(
            String url,
            String title,
            String snippet,
            String plainText,
            List<KeywordDefinition> keywords
    ) {
        List<KeywordMatch> matches = wordCounter.countMatches(plainText, keywords);
        double pageScore = matches.stream().mapToDouble(KeywordMatch::score).sum();
        return new WebPageResult(url, title, snippet, plainText, matches, pageScore);
    }
}
