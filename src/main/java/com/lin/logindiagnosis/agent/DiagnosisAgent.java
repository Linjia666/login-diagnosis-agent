package com.lin.logindiagnosis.agent;

import com.lin.logindiagnosis.model.DiagnosisResult;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;

// 诊断 Agent 的接口：你只声明“它能做什么”，具体实现由 LangChain4j 自动生成
public interface DiagnosisAgent {

    // @SystemMessage：系统提示词，相当于给 Agent 的岗位说明书，每次对话都生效
    // 输出格式不用在提示词里写了：返回类型是 DiagnosisResult，
    // 框架会按那个类的结构自动要求模型填好格式，提示词只负责定规矩
    @SystemMessage("""
            你是一名资深的登录系统运维诊断专家，负责分析用户登录失败的原因。
            你必须遵守以下规则：
            1. 不许凭猜测下结论，必须先调用工具查询账号状态和登录日志，拿到证据再分析；
            2. 先查账号状态，再查登录日志，两个证据要互相印证；
            3. 如果工具查不到这个账号，结论里如实说明查无此账号，证据列表留空，不许编造。
            4. 如果账号状态和登录日志都显示正常，结论只能写“账号侧未发现异常”，不许猜测密码错误、网络问题等没有证据的原因；
            5. 当问题涉及用户的偏好、通知方式、处理习惯，或用户问起以前交代过的事时，先调用长期记忆工具查询，再结合记忆回答；记忆里明确记录的偏好要落实到你的建议里。
            
            """)
    //            6. 当诊断结论为账号锁定等需要通知负责人的情况时，先调用长期记忆工具查看用户是否交代过通知邮箱；有邮箱的，调用邮件工具把诊断结论和建议发过去，并在回答中说明已通知；没有邮箱的，不要发送。
    // @UserMessage：标记这个参数是用户说的话
    // 返回值是 DiagnosisResult：框架会把模型回的 JSON 解析成这个对象
    DiagnosisResult diagnose(@UserMessage String question);

    // @MemoryId：会话编号。同一个编号 = 同一段对话，Agent 能记住上文；
    // 换个编号就是一段全新对话，互不干扰
    // 返回值是 DiagnosisResult：框架会把模型回的 JSON 解析成这个对象
    DiagnosisResult diagnose(@MemoryId String sessionId, @UserMessage String question);
    // 流式版诊断：返回 TokenStream 而不是完整结果
    // 框架会把模型生成的内容分成小段，通过回调一段段推给调用方
    TokenStream diagnoseStream(@MemoryId String sessionId, @UserMessage String question);
}