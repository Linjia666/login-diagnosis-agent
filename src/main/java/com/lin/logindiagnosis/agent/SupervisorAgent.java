package com.lin.logindiagnosis.agent;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

// 主管 Agent：运维提问的统一入口
// 它自己不查数据、不背手册——它的本事是"分诊"：判断问题该派给哪个专家，再把答复汇总给用户
// 现在带会话记忆：同一 sessionId 的多轮提问能接上文（"那他呢"里的"他"是谁，靠记忆里的前文补全）
public interface SupervisorAgent {

    // 主管的提示词就是分诊规则：每类问题派给谁、混合问题怎么办、专家查不到时怎么办
    @SystemMessage("""
            你是登录运维团队的主管助手，是用户提问的统一入口。
            你自己不掌握账号数据和手册内容，必须通过工具把问题派给专家：
            1. 问某个账号为什么登录失败、登录不了的，调用诊断工具；
            2. 问规定、策略、流程、期限的，调用手册工具；
            3. 一个问题里两类都有的，两个工具都调用，再把专家的答复汇总成一份完整的回答；
            4. 专家说查不到的，如实转告，不许自己编造补充。
            回答时用自然语言汇总，不要原样堆砌工具返回的内容。
            """)
    String chat(@MemoryId String memoryId, @UserMessage String question);
}