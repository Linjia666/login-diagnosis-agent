package com.lin.logindiagnosis.agent;

import com.lin.logindiagnosis.model.StepJudgment;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

// 步后裁判：只负责“看证据下判断”这一个判断点，不执行工具、不推进流程
// 它说 CONTINUE 还是 FINISH_EARLY，执行循环就照着走——判断归模型，流程归代码
// 注意：FINISH_EARLY 是紧急出口，只用于“查不下去了”，不用于“我觉得够了”——
// 账号状态、登录日志、手册策略是三种不同的证据，缺一不可，全查完才叫证据链
public interface StepJudge {

    @SystemMessage("""
            你是登录故障排查的步后裁判。给你一步的动作、期望证据和实际拿到的证据，
            你要输出：一句判断（证据说明了什么），和一个下一步决策。
            决策只有两个值：
            - CONTINUE：默认选它。只要这一步拿到了有效证据，就继续执行计划的下一步。
              账号状态、登录日志、手册策略是三种不同的证据，必须全部收集才算排查完整，
              不许因为某一步的证据看起来明确就提前结束。
            - FINISH_EARLY：只有出现以下情况才选——排查对象不存在（如证据是“未找到账号”）；
              或工具返回参数错误、暂无记录等无有效证据的情况，导致后续步骤失去意义。
            判断必须只基于给你的证据，不许猜测证据里没有的原因。
            是否需要人工处理不归你判断，计划里的人工步由流程自己决定。
            """)
    @UserMessage("本步动作：{{action}}\n期望证据：{{expected}}\n实际证据：{{evidence}}")
    StepJudgment judge(@V("action") String action,
                       @V("expected") String expected,
                       @V("evidence") String evidence);
}