package com.lin.logindiagnosis.config;

import com.lin.logindiagnosis.rag.KeywordContentRetriever;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.loader.ClassPathDocumentLoader;
import dev.langchain4j.data.document.parser.TextDocumentParser;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

// RAG 的配置类：把运维手册按章节切分、向量化入库，并造出检索器
@Configuration
public class RagConfig {

    // @Bean：内存向量库，存“文本段 + 向量坐标 + 元数据”
    @Bean
    public EmbeddingStore<TextSegment> embeddingStore() {
        return new InMemoryEmbeddingStore<>();
    }

    // @Bean：内容检索器；造它的过程中顺便完成手册入库
    @Bean
    public ContentRetriever contentRetriever(EmbeddingModel embeddingModel,
                                             EmbeddingStore<TextSegment> embeddingStore) {
        // 加载整本手册
        Document whole = ClassPathDocumentLoader.loadDocument(
                "manual/login-ops-manual.txt", new TextDocumentParser());

        // 结构切分：按手册自己的章节（一、二、三…）拆开，而不是按字数硬切
        // 每一章做成一个独立 Document，并把章节名写进元数据（metadata）
        // 元数据的作用：检索命中后能知道这段出自哪一章，后面回答时可以标出处
        List<Document> chapters = new ArrayList<>();
        // 用正则在“行首是中文数字+顿号”的位置切开，(?=...) 表示切在这些位置之前，标题本身保留在新段开头
        String[] parts = whole.text().split("(?m)(?=^[一二三四五六七八九十]+、)");
        for (String part : parts) {
            String text = part.trim();
            if (text.isEmpty()) {
                continue;
            }
            // 章节名 = 这一段的第一行，例如“一、账号锁定策略”
            String chapter = text.lines().findFirst().orElse("未命名");
            chapters.add(Document.from(text, Metadata.from("chapter", chapter)));
            System.out.println("手册章节入库：" + chapter);
        }

        // 入库：切分器给了一个很大的长度（1000字），意思是“章节内部不要再切了”
        // 咱们每章都不到 300 字，所以每章正好变成一个完整的段——结构优先、长度兜底
        EmbeddingStoreIngestor ingestor = EmbeddingStoreIngestor.builder()
                .documentSplitter(DocumentSplitters.recursive(1000, 0))
                .embeddingModel(embeddingModel)
                .embeddingStore(embeddingStore)
                .build();
        ingestor.ingest(chapters);
        System.out.println("运维手册入库完成，共 " + chapters.size() + " 段");

        // 检索器：最多返回 3 段，相似度低于 0.5 的不要
        return EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(embeddingModel)
                .maxResults(3)
                .minScore(0.5)
                .build();
    }

    // @Bean：关键词检索器，和向量检索器并行工作
    @Bean
    public KeywordContentRetriever keywordContentRetriever() {
        return new KeywordContentRetriever();
    }
}