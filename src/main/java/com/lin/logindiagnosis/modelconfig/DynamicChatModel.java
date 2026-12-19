package com.lin.logindiagnosis.modelconfig;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

import java.util.List;
import java.util.Set;

// 动态对话模型代理：同时实现 ChatModel 与 StreamingChatModel，每次调用在入口读取当前生效快照并委托
// Agent Bean 在启动时只捕获这一个稳定代理，热切换后无需重建 Bean，下一次调用即用新模型
// 变体：CHAT（问答/规划/判定/验证/主管摘要）走当前配置的主对话客户端；EXTRACTOR（记忆提炼）走低温度 JSON 客户端
public class DynamicChatModel implements ChatModel, StreamingChatModel {

    public enum Variant {
        CHAT,
        EXTRACTOR
    }

    private final ModelRuntime runtime;
    private final Variant variant;

    public DynamicChatModel(ModelRuntime runtime, Variant variant) {
        this.runtime = runtime;
        this.variant = variant;
    }

    // 当前生效的对话客户端（记忆提炼走 extractorModel）
    private ChatModel chatDelegate() {
        ModelRuntime.ActiveState state = runtime.currentActive();
        return variant == Variant.EXTRACTOR ? state.extractorModel() : state.chatModel();
    }

    private StreamingChatModel streamingDelegate() {
        return runtime.currentActive().streamingModel();
    }

    // 非流式调用：直接委托底层 OpenAiChatModel，请求默认参数由底层模型自己合并
    @Override
    public ChatResponse chat(ChatRequest request) {
        return chatDelegate().chat(request);
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        return chat(request);
    }

    // 接口默认 chat() 会先读 defaultRequestParameters 再合并，所以这里必须委托当前底层模型的默认参数
    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return chatDelegate().defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return chatDelegate().listeners();
    }

    @Override
    public ModelProvider provider() {
        return chatDelegate().provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return chatDelegate().supportedCapabilities();
    }

    // 流式调用：委托当前生效的流式客户端；记忆提炼模型不提供流式能力
    @Override
    public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
        if (variant == Variant.EXTRACTOR) {
            throw new UnsupportedOperationException("记忆提炼模型不支持流式调用");
        }
        streamingDelegate().chat(request, handler);
    }

    @Override
    public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
        chat(request, handler);
    }
}
