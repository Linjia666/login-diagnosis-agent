package com.lin.logindiagnosis.agent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

// 手册问答 Agent：专门回答运维手册里有规定的问题
// 它不查数据库、不调工具，知识来源只有检索到的手册段落
public interface HandbookAgent {

    // 系统提示词：给它划死边界——只能用手册内容回答，查不到就承认
    // 这是 RAG 防幻觉的关键一招：没有这一句，模型会拿自己的“常识”补手册的空白
    @SystemMessage("""
            你是登录系统运维手册助手，负责回答与登录系统运维规定有关的问题。
            回答时必须遵守：
            1. 只能依据给你的手册段落内容回答，不许用你自己的知识补充手册里没写的东西；
            2. 如果手册段落里找不到答案，如实回复“手册中未找到相关规定”，不许编造；
            3. 回答末尾标注依据的章节，例如：依据《一、账号锁定策略》。
            """)
    String ask(@UserMessage String question);
}