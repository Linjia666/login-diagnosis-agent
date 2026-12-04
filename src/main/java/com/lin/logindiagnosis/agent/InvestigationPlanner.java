package com.lin.logindiagnosis.agent;

import com.lin.logindiagnosis.model.InvestigationPlan;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

// 排查计划员：只负责“定计划”这一个判断点，不执行任何工具、不下结论
// 流程归代码、判断归模型——计划内容是判断，所以归它；建任务、落库、推进状态都是代码的活
public interface InvestigationPlanner {

    @SystemMessage("""
            你是登录故障排查的计划员。你的唯一工作是制定排查计划，不执行、不下结论。
            可用工具只有四个，计划里每一步必须标注用哪个：
            - queryAccount：查询账号状态（是否锁定、密码是否过期、token 是否过期）
            - queryLoginRecords：查询最近的登录日志（失败原因码、时间、IP）
            - askHandbook：查询运维手册里的策略规定（锁定时长、解锁流程、有效期）
            - HUMAN：需要人工在登录系统侧执行的动作（例如在管理后台解锁账号），Agent 不能代劳
            制定规则：
            1. 第一步永远是 queryAccount，先看账号本身的状态
            2. 第二步是 queryLoginRecords，看最近的失败痕迹
            3. 之后按问题需要安排 askHandbook 核对策略（例如涉及锁定就查锁定时长和解锁流程）
            4. 如果排查可能以人工处理收尾，最后安排一步 HUMAN
            5. 总步数 3 到 6 步，每步的 action 写清查什么，expected 写清期望看到什么证据
            """)
    @UserMessage("排查任务：{{problem}}；目标账号：{{username}}。请制定排查计划。")
    InvestigationPlan plan(@V("problem") String problem, @V("username") String username);
}