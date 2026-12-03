package com.lin.logindiagnosis.config;

import com.lin.logindiagnosis.agent.DiagnosisAgent;
import com.lin.logindiagnosis.tool.AccountTool;
import com.lin.logindiagnosis.tool.LoginLogTool;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

// @Configuration：告诉 Spring 这是一个配置类，启动时要读它，
// 里面用 @Bean 造出来的对象都归 Spring 管理
@Configuration
public class LlmConfig {

    // @Value：把配置文件里 bigmodel.api-key 的值读进来，
    // 配置文件里再用 ${BIGMODEL_API_KEY} 引用环境变量，所以 Key 不进代码
    @Value("${bigmodel.api-key}")
    private String apiKey;

    // @Bean：亲手把大模型客户端造出来交给 Spring，
    // 以后任何类想用模型，注入 ChatModel 就能拿到它
    @Bean
    public ChatModel chatModel() {
        // 建造者模式：一步步把参数配齐，最后 build() 造出对象
        return OpenAiChatModel.builder()
                .apiKey(apiKey)                 // 智谱的 Key（从环境变量来的，没写死）
                .baseUrl("https://open.bigmodel.cn/api/paas/v4")  // 智谱的 OpenAI 兼容接口地址
                .modelName("glm-4-flash")       // 模型：免费额度、支持工具调用
                .temperature(0.3)               // 随机性：越低越稳定，诊断场景不要太发散
                .timeout(Duration.ofSeconds(60)) // 最多等 60 秒，防止卡死
                .logRequests(false)              // 开发期打开：控制台打印发给模型的请求
                .logResponses(false)             // 开发期打开：控制台打印模型返回的原文
                .build();
    }

    // @Bean：把模型、工具、记忆组装成诊断 Agent，交给 Spring 管理
    // 方法参数里的三个对象，都是 Spring 从自己管的 Bean 里找出来递给你的——这就是依赖注入
    @Bean
    public DiagnosisAgent diagnosisAgent(ChatModel chatModel,
                                         AccountTool accountTool,
                                         LoginLogTool loginLogTool) {
        // AiServices 是 LangChain4j 的组装工厂：
        // 你给它接口 + 模型 + 工具 + 记忆，它在运行时生成一个能自己调工具的 Agent 实现
        return AiServices.builder(DiagnosisAgent.class)
                .chatModel(chatModel)              // 大脑：负责思考和说话
                .tools(accountTool, loginLogTool)  // 双手：能查账号、能查日志（只注册一次！）
                // 记忆仓库：按 sessionId 分开存对话历史，每个会话最多记最近 10 条消息
                // MessageWindowChatMemory 的“窗口”就是这个意思：太老的会自动忘掉，防止上下文无限膨胀
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.withMaxMessages(10))
                .build();
    }
}