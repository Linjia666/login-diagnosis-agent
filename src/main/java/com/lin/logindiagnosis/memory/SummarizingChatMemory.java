package com.lin.logindiagnosis.memory;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;

// 带摘要压缩的对话记忆：旧消息不直接扔，先让模型压成摘要再扔
// 结构永远是：[系统提示词] + [历史摘要（一条）] + [最近几条原文]
@RequiredArgsConstructor
public class SummarizingChatMemory implements ChatMemory {

    // 摘要消息的固定开头标记，靠它在一堆消息里认出“这条是摘要”
    private static final String SUMMARY_PREFIX = "";

    // 保留原文的条数：最近这么多条不压缩，保证当前话题的细节完整
    private static final int KEEP_RECENT = 4;

    // 触发压缩的总长度：非系统消息超过这个数就压缩一次
    private static final int MAX_MESSAGES = 8;

    private final Object id; // 会话 id（就是 sessionId）
    private final ChatMemoryStore store; // 落地仓库，就是上面的 JDBC 仓库
    private final ChatModel chatModel; // 压缩摘要要用聊天模型来写

    @Override
    public Object id() {
        return id;
    }

    // 取消息：直接从仓库读最新版本
    @Override
    public List<ChatMessage> messages() {
        return new ArrayList<>(store.getMessages(id));
    }

    // 存消息：先正常追加，超长了就触发一次压缩，最后落库
    @Override
    public void add(ChatMessage message) {
        List<ChatMessage> messages = messages();
        messages.add(message);
        if (countConversation(messages) > MAX_MESSAGES) {
            messages = compress(messages);
        }
        store.updateMessages(id, messages);
    }

    @Override
    public void clear() {
        store.deleteMessages(id);
    }

    // 数真正的对话消息有多少条（系统提示词和摘要不算）
    private long countConversation(List<ChatMessage> messages) {
        return messages.stream()
                .filter(m ->!(m instanceof SystemMessage))
                .count();
    }

    // 压缩：把最老的一批对话消息交给模型，生成（或更新）摘要
    private List<ChatMessage> compress(List<ChatMessage> messages) {
// 分三摊：旧摘要、系统提示词、对话消息
        String oldSummary = "";
        List<ChatMessage> systemMessages = new ArrayList<>();
        List<ChatMessage> conversation = new ArrayList<>();
        for (ChatMessage m: messages) {
            if (m instanceof SystemMessage sm && sm.text().startsWith(SUMMARY_PREFIX)) {
                oldSummary = sm.text().substring(SUMMARY_PREFIX.length());
            } else if (m instanceof SystemMessage) {
                systemMessages.add(m);
            } else {
                conversation.add(m);
            }
        }

// 要压缩的 = 对话消息里除了最近 KEEP_RECENT 条之外的全部
        int cut = conversation.size() - KEEP_RECENT;
// 安全阀：切点落在“工具结果”上就往前多留一条，不能拆散工具调用和它的结果
        while (cut > 0 && conversation.get(cut) instanceof ToolExecutionResultMessage) {
            cut--;
        }
        if (cut <= 0) {
            return messages;
        }
        List<ChatMessage> toSummarize = conversation.subList(0, cut);
        List<ChatMessage> recent = conversation.subList(cut, conversation.size());

// 待压缩消息拼成文本，连同旧摘要一起交给模型产出新摘要（合并，不是覆盖）
        StringBuilder prompt = new StringBuilder();
        prompt.append("把下面的对话内容压缩成一段简洁的中文摘要，只保留关键事实：")
                .append("涉及的账号、故障原因、给出的处理建议。不要寒暄，不要编造。\n");
        if (!oldSummary.isBlank()) {
            prompt.append("\n").append(oldSummary).append("\n");
        }
        prompt.append("\n");
        for (ChatMessage m: toSummarize) {
            prompt.append(describe(m)).append("\n");
        }
        String newSummary = chatModel.chat(prompt.toString());

// 重新组装：系统提示词 + 新摘要 + 最近原文
        List<ChatMessage> result = new ArrayList<>();
        result.addAll(systemMessages);
        result.add(SystemMessage.from(SUMMARY_PREFIX + newSummary));
        result.addAll(recent);
        System.out.println("记忆压缩完成，摘要：" + newSummary);
        return result;
    }

    // 把一条消息转成给摘要模型看的一行文本
    private String describe(ChatMessage m) {
        if (m instanceof UserMessage um) {
            return "用户：" + um.singleText();
        }
        if (m instanceof AiMessage am) {
            if (am.hasToolExecutionRequests()) {
                return "助手：[调用了工具查询数据]";
            }
            return "助手：" + am.text();
        }
        if (m instanceof ToolExecutionResultMessage) {
            return "工具：[返回了查询结果]";
        }
        return "系统：" + m;
    }
}