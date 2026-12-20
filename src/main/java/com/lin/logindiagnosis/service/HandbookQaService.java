package com.lin.logindiagnosis.service;

import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.rag.KeywordContentRetriever;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 手册问答（带引用片段）：回答仍由现有 HandbookAgent 生成（提示词与检索链路不改），
// 引用片段由同一组检索器（向量 + 关键词）对同一问题再查一遍、按“章节 + 片段”去重得到；
// 检索不到就返回空数组，不编造引用。仅 /api/handbook/qa 使用，原 /api/handbook/ask 保持纯文本不变
// 已知取舍：引用来自同组检索器再次检索（非 Agent 内部 RRF 后的最终上下文），顺序/取舍可能与注入段落略有差异
@Service
public class HandbookQaService {

    private static final Logger log = LoggerFactory.getLogger(HandbookQaService.class);

    private final HandbookAgent handbookAgent;
    private final ContentRetriever contentRetriever;
    private final KeywordContentRetriever keywordContentRetriever;

    public HandbookQaService(HandbookAgent handbookAgent,
                             @Qualifier("contentRetriever") ContentRetriever contentRetriever,
                             KeywordContentRetriever keywordContentRetriever) {
        this.handbookAgent = handbookAgent;
        this.contentRetriever = contentRetriever;
        this.keywordContentRetriever = keywordContentRetriever;
    }

    // 返回 {question, answer, citations:[{chapter, snippet}]}；answer 原样返回 Agent 文本，不做改写
    public Map<String, Object> ask(String question) {
        String answer = handbookAgent.ask(question);
        List<Map<String, String>> citations = collectCitations(question);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("question", question);
        result.put("answer", answer);
        result.put("citations", citations);
        return result;
    }

    // 两路检索器各取一次并合并：先去向量检索结果，再补关键词检索结果，同章节同片段只保留一条；
    // 单路检索失败（如 embedding 服务不可用）只丢弃该路引用并记警告，不影响另一路与已生成的回答
    private List<Map<String, String>> collectCitations(String question) {
        Query query = Query.from(question);
        Map<String, Map<String, String>> dedup = new LinkedHashMap<>();
        addCitations(retrieveSafely("向量", contentRetriever, query), dedup);
        addCitations(retrieveSafely("关键词", keywordContentRetriever, query), dedup);
        return new ArrayList<>(dedup.values());
    }

    // 单路检索保护：异常降级为空列表，让 /api/handbook/qa 仍返回回答与可用引用
    private List<Content> retrieveSafely(String name, ContentRetriever retriever, Query query) {
        try {
            return retriever.retrieve(query);
        } catch (Exception e) {
            log.warn("手册引用收集：{}检索失败，引用降级跳过该路：{}", name, e.getMessage());
            return null;
        }
    }

    // 把 Content 列表转成 {chapter, snippet}；缺章节名按“未命名”，空片段跳过
    private void addCitations(List<Content> contents, Map<String, Map<String, String>> dedup) {
        if (contents == null) {
            return;
        }
        for (Content content : contents) {
            if (content == null || content.textSegment() == null) {
                continue;
            }
            String snippet = content.textSegment().text();
            if (snippet == null || snippet.isBlank()) {
                continue;
            }
            String chapter = content.textSegment().metadata() != null
                    ? content.textSegment().metadata().getString("chapter") : null;
            String chapterText = (chapter == null || chapter.isBlank()) ? "未命名" : chapter.trim();
            String trimmedSnippet = snippet.trim();
            String key = chapterText + "\n" + trimmedSnippet;
            if (dedup.containsKey(key)) {
                continue;
            }
            Map<String, String> item = new LinkedHashMap<>();
            item.put("chapter", chapterText);
            item.put("snippet", trimmedSnippet);
            dedup.put(key, item);
        }
    }
}
