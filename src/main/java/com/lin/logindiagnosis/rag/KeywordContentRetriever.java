package com.lin.logindiagnosis.rag;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.loader.ClassPathDocumentLoader;
import dev.langchain4j.data.document.parser.TextDocumentParser;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 关键词检索器：向量检索的搭档，专攻“必须字面命中”的词，比如失败原因码
// 实现框架的 ContentRetriever 接口，就能和向量检索器并排接进同一个 Agent
public class KeywordContentRetriever implements ContentRetriever {

    // 手册切好的段落（和向量库里同一批内容，这边只存原文，不存向量）
    private final List<TextSegment> segments = new ArrayList<>();

    public KeywordContentRetriever() {
        // 把手册按章节再切一份放在内存里——关键词检索不需要向量，只需要原文
        Document whole = ClassPathDocumentLoader.loadDocument(
                "manual/login-ops-manual.txt", new TextDocumentParser());
        String[] parts = whole.text().split("(?m)(?=^[一二三四五六七八九十]+、)");
        for (String part : parts) {
            String text = part.trim();
            if (!text.isEmpty()) {
                String chapter = text.lines().findFirst().orElse("未命名");
                segments.add(TextSegment.from(text, Metadata.from("chapter", chapter)));
            }
        }
    }

    // 框架每次提问时会调用这个方法：给它问题，还它命中的段落
    @Override
    public List<Content> retrieve(Query query) {
        String q = query.text();
        return segments.stream()
                // 第一步：给每一段打分，段落和分数绑在一起往下传
                .map(segment -> new ScoredSegment(segment, score(q, segment.text())))
                // 第二步：没命中的（0 分）扔掉
                .filter(item -> item.score() > 0)
                // 第三步：按得分从高到低排序——上次就漏了这一步，
                // 结果是按手册顺序取前两段，把得分最高的第五章切掉了
                .sorted(Comparator.comparingInt(ScoredSegment::score).reversed())
                // 第四步：排序之后才取前 2 段，这时取到的才是真·最相关
                .limit(2)
                // 打印命中日志，方便在控制台确认这一路有没有干活
                .peek(item -> System.out.println("关键词检索命中："
                        + item.segment().metadata().getString("chapter")
                        + "，得分 " + item.score()))
                .map(item -> Content.from(item.segment()))
                .toList();
    }

    // 小记录类型：把一个段落和它算出的得分绑成一对，方便中间排序
    private record ScoredSegment(TextSegment segment, int score) {
    }
    // 打分规则：原因码字面命中给高分，普通词重合给低分
    private int score(String query, String text) {
        int score = 0;
        // 先找问题里的大写代号（如 TOKEN_EXPIRED）：段落里一字不差出现，给 10 分
        Matcher matcher = Pattern.compile("[A-Z][A-Z_]{2,}").matcher(query);
        while (matcher.find()) {
            if (text.contains(matcher.group())) {
                score += 10;
            }
        }
        // 再看普通关键词：把问题切成两个字的词组，段落里出现一个给 1 分
        for (int i = 0; i + 2 <= query.length(); i++) {
            String word = query.substring(i, i + 2);
            if (text.contains(word)) {
                score += 1;
            }
        }
        return score;
    }
}