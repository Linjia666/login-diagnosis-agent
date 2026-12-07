package com.lin.logindiagnosis.config;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.agent.HandbookAgent;
import com.lin.logindiagnosis.agent.MemoryExtractor;
import com.lin.logindiagnosis.agent.SupervisorAgent;
import com.lin.logindiagnosis.memory.SummarizingChatMemory;
import com.lin.logindiagnosis.memory.store.JdbcChatMemoryStore;
import com.lin.logindiagnosis.observe.TracingChatModelListener;
import com.lin.logindiagnosis.rag.KeywordContentRetriever;
import com.lin.logindiagnosis.tool.AccountTool;
import com.lin.logindiagnosis.tool.AgentTools;
import com.lin.logindiagnosis.tool.LoginLogTool;
import com.lin.logindiagnosis.tool.MemoryTool;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.content.aggregator.DefaultContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.service.AiServices;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.lin.logindiagnosis.observe.ModelLogListener;
import com.lin.logindiagnosis.observe.ModelLogListener;
import java.util.List;
import java.time.Duration;

// @Configuration：告诉 Spring 这是一个配置类，启动时要读它，
// 里面用 @Bean 造出来的对象都归 Spring 管理
@Configuration
public class LlmConfig {

    // @Value：把配置文件里 bigmodel.api-key 的值读进来（值来自环境变量，Key 不进代码）
    @Value("${bigmodel.api-key}")
    private String apiKey;

    // @Bean：普通模型客户端，处理非流式的调用（返回完整结果才给）
    @Bean
    public ChatModel chatModel(TracingChatModelListener tracingListener) {
        return OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")
                .modelName("glm-4-flash")
                .temperature(0.3)
                .timeout(Duration.ofSeconds(60))
                .listeners(List.of(new ModelLogListener(), tracingListener))
                .logRequests(false)
                .logResponses(false)
                .build();
    }

    // @Bean：流式模型客户端，参数和普通版完全一样，
    // 唯一区别是它能把生成内容一段段往外推（打字机效果就靠它）
    @Bean
    public StreamingChatModel streamingChatModel() {
        return OpenAiStreamingChatModel.builder()
                .apiKey(apiKey)
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")
                .modelName("glm-4-flash")
                .temperature(0.3)
                .timeout(Duration.ofSeconds(120))
                .build();
    }

    // @Bean：组装诊断 Agent
    // 记忆链路：SummarizingChatMemory（摘要策略）→ JdbcChatMemoryStore（版本化落库 MySQL）
    @Bean
    public DiagnosisAgent diagnosisAgent(ChatModel chatModel,
                                         StreamingChatModel streamingChatModel,
                                         AccountTool accountTool,
                                         LoginLogTool loginLogTool,
                                         JdbcChatMemoryStore chatMemoryStore,
                                         MemoryTool memoryTool) {
        return AiServices.builder(DiagnosisAgent.class)
                .chatModel(chatModel)                    // 非流式方法走这个模型
                .streamingChatModel(streamingChatModel)  // 返回 TokenStream 的流式方法走这个模型
                .tools(accountTool, loginLogTool, memoryTool)  // 工具：查账号、查日志、查长期记忆
                // 记忆：带摘要压缩的自定义记忆，存取走 MySQL 的版本化仓库
                // 对话变长时旧消息先被压成摘要；每次保存都新增一个快照版本，重启不丢
                .chatMemoryProvider(memoryId -> new SummarizingChatMemory(memoryId, chatMemoryStore, chatModel))
                .build();
    }

    // @Bean：向量模型（Embedding 模型），和聊天模型是两个不同的模型
    // 它的工作是把一段文字变成一串数字（向量），文字意思越接近，向量距离越近
    // RAG 靠它把“用户的问题”和“手册的段落”按语义匹配起来，而不是按关键词硬碰
    @Bean
    public EmbeddingModel embeddingModel() {
        return OpenAiEmbeddingModel.builder()
                .apiKey(apiKey)                 // 还是智谱的 Key
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")  // 同一个兼容接口地址
                .modelName("embedding-3")       // 智谱的向量模型，和 glm-4-flash 分工不同
                .timeout(Duration.ofSeconds(60))
                .build();
    }

    // @Bean：组装手册问答 Agent（混合检索版）
    // 两路检索器各搜各的，结果经聚合器按排名融合后再注入提示词
    @Bean
    public HandbookAgent handbookAgent(ChatModel chatModel,
                                       ContentRetriever contentRetriever,
                                       KeywordContentRetriever keywordContentRetriever) {
        return AiServices.builder(HandbookAgent.class)
                .chatModel(chatModel)
                .retrievalAugmentor(DefaultRetrievalAugmentor.builder()
                        // 两路检索器：向量路管语义，关键词路管代号这类精确词
                        // 这个 builder 没有一次传多个的方法，靠连调两次 contentRetriever 追加
                        .contentRetriever(contentRetriever)
                        .contentRetriever(keywordContentRetriever)
                        // 聚合器：负责把两路结果按排名融合（RRF）成一份再注入
                        .contentAggregator(new DefaultContentAggregator())
                        .build())
                .build();
    }

    // @Bean：组装记忆提炼 Agent
    // 给它配一个专用模型：温度低（输出稳定、少发挥）、输出上限大（防 JSON 写一半被截断）
    // 另外开了 JSON 模式，强制它输出完整合法的 JSON，降低解析失败率
    @Bean
    public MemoryExtractor memoryExtractor() {
        ChatModel extractorModel = OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")
                .modelName("glm-4-flash")
                .temperature(0.1)
                .maxTokens(2048)
                .timeout(Duration.ofSeconds(60))
                .responseFormat("json_object")
                .build();
        return AiServices.builder(MemoryExtractor.class)
                .chatModel(extractorModel)
                .build();
    }

    // @Bean：组装主管 Agent
    // 它手里没有数据源，只有一组"下属工具"——两个专家 Agent 被包装在里面
    // 记忆和诊断 Agent 共用同一套（摘要压缩 + 版本化落库），靠 memoryId 的 sup- 前缀分开存
    @Bean
    public SupervisorAgent supervisorAgent(ChatModel chatModel,
                                           AgentTools agentTools,
                                           JdbcChatMemoryStore chatMemoryStore) {
        return AiServices.builder(SupervisorAgent.class)
                .chatModel(chatModel)
                .tools(agentTools)
                .chatMemoryProvider(memoryId -> new SummarizingChatMemory(memoryId, chatMemoryStore, chatModel))
                .build();
    }
}