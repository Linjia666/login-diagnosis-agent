package com.lin.logindiagnosis.config;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.tool.AccountTool;
import com.lin.logindiagnosis.tool.LoginLogTool;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
    public ChatModel chatModel() {
        return OpenAiChatModel.builder()
                .apiKey(apiKey)
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")
                .modelName("glm-4-flash")
                .temperature(0.3)
                .timeout(Duration.ofSeconds(60))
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
    // 参数里的四个对象都是 Spring 递进来的现成 Bean——这就是依赖注入
    @Bean
    public DiagnosisAgent diagnosisAgent(ChatModel chatModel,
                                         StreamingChatModel streamingChatModel,
                                         AccountTool accountTool,
                                         LoginLogTool loginLogTool) {
        return AiServices.builder(DiagnosisAgent.class)
                .chatModel(chatModel)                    // 非流式方法走这个模型
                .streamingChatModel(streamingChatModel)  // 返回 TokenStream 的流式方法走这个模型
                .tools(accountTool, loginLogTool)        // 工具：查账号、查日志
                // 记忆仓库：按 sessionId 分开存，每个会话最多记最近 10 条
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.withMaxMessages(10))
                .build();
    }
}