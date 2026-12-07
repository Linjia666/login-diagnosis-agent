package com.lin.logindiagnosis.observe;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import com.lin.logindiagnosis.observe.TracingChatModelListener;
import java.util.stream.Collectors;

// 模型调用监听器（摘要版）：每次调用打一行人话——消息数、工具、token、耗时、结束原因
// 排障和算成本都靠它；框架内部的隐藏调用（比如摘要压缩）也会被它照出来
public class ModelLogListener implements ChatModelListener {

    // 记每次请求发出的时刻：请求和响应在同一线程上成对出现，用 ThreadLocal 存最稳妥
    private static final ThreadLocal<Long> START_TIME = new ThreadLocal<>();

    // 请求发出前：记下时刻，只打消息条数（条数异常膨胀往往就是记忆出问题了）
    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        START_TIME.set(System.currentTimeMillis());
        System.out.println("消息数=" + requestContext.chatRequest().messages().size());
    }

    // 响应回来：提炼四样——调的工具名、token 用量、本次耗时、结束原因
    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        ChatResponse response = responseContext.chatResponse();
        AiMessage aiMessage = response.aiMessage();
        String tools = aiMessage.toolExecutionRequests().isEmpty()
                ? "无"
                : aiMessage.toolExecutionRequests().stream()
                .map(request -> request.name())
                .collect(Collectors.joining(", "));
        TokenUsage usage = response.metadata().tokenUsage();
        long cost = START_TIME.get() == null? -1: System.currentTimeMillis() - START_TIME.get();
        System.out.println("工具调用=" + tools
                + "，token=" + (usage == null? "未知": usage.totalTokenCount())
                + "，耗时=" + cost + "ms"
                + "，结束原因=" + response.metadata().finishReason());
    }

    // 出错：打出异常本身，定位哪一环炸的
    @Override
    public void onError(ChatModelErrorContext errorContext) {
        System.out.println("" + errorContext.error());
    }

}