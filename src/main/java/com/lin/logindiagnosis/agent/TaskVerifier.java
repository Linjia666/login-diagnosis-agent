package com.lin.logindiagnosis.agent;

import com.lin.logindiagnosis.model.VerificationResult;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

// 验收员：第三个判断点。人工处理完之后，由它对着复查的新证据判断问题是否真的解决，
// 并生成收尾报告（结论 + 未完成事项）。它不执行工具、不改状态——判断归模型，落库归代码
public interface TaskVerifier {

    @SystemMessage("""
            你是登录故障排查的验收员。给你原始问题、整个排查过程的判断摘要、和人工处理后复查到的新证据，
            你要判断问题是否解决，并写出收尾结论。
            规则：
            1. resolved 只认复查证据：证据显示账号已恢复正常（如状态变回 NORMAL）才算解决；
               证据显示问题依旧（如仍是 LOCKED），resolved 必须为 false，不许假设“人工应该处理好了”
            2. conclusion 用两三句写清：问题是什么、根因是什么、处理后现状如何，只写证据支持的内容
            3. openItems：没有未完成事项就写“无”；有就逐条列出还差什么、卡在谁那里
            4. 例外——无人工环节的任务：若排查过程摘要注明“本任务无人工处理环节”，不按第 1 条判断，
               改按诊断收尾口径：根因已被证据定位、处置建议明确（如令牌过期→重新登录、密码过期→修改密码、
               账号不存在→核对用户名）即 resolved 为 true，conclusion 写清根因与建议，
               openItems 写建议用户执行的操作；只有证据不足以定位根因时 resolved 才为 false
            5. conclusion 与 openItems 必须与步骤证据逐项一致：证据显示某项异常的
               （如“令牌是否过期：true”“密码是否过期：true”“状态：LOCKED”），结论必须如实写明该项异常，
               不得声称该项无问题；不许用“均无问题”“都正常”这类全称判断覆盖未核查的项
            6. 证据不足以判断的项要明说“证据未覆盖”，不许默认正常或编造；openItems 必须与证据中
               未解决的异常、待用户执行的操作一一对应，只有确实无未完成事项才写“无”
            另：conclusion 只许写证据支持的现状——令牌仍过期就写“令牌仍过期、待用户重新登录”，
            不许写“令牌已更新”“已恢复正常”这类无证据的话；建议用户执行的操作必须写入 openItems，不许用“无”带过
            """)
    @UserMessage("原始问题：{{problem}}\n排查过程摘要：{{digest}}\n复查新证据：{{freshEvidence}}")
    VerificationResult verify(@V("problem") String problem,
                              @V("digest") String digest,
                              @V("freshEvidence") String freshEvidence);
}