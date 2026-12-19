package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.service.AuthInternalClient;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 账号查询工具（进阶版）：参数先校验，查无此人明确告知，异常不外抛
@Component
@RequiredArgsConstructor
public class AccountTool {

    private final AuthInternalClient authInternalClient;

    // @Tool 描述是写给模型看的“调用说明书”：什么时候必须调、参数给什么，都写清
    // 描述越明确，模型调用越稳定——这是工具进阶的第一课
    @Tool("查询指定账号的状态信息，包括账号状态（正常/锁定/禁用）、密码是否过期、令牌是否过期。诊断某人的登录问题时必须先调用本工具核对账号状态")
    public String queryAccount(
            // @P：给参数写说明，同样是写给模型看的
            @P("要查询的用户名，例如 lisi") String username) {
        // 参数校验：模型偶尔传空或带空格，先在门口挡住，别拿脏参数查库
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        try {
            Account account = authInternalClient.findAccount(username);
            // 查无此人要明说：原来返回 null，模型不知道发生了什么；明说它才能如实转告用户
            if (account == null) {
                return "未找到账号：" + username.trim();
            }
            // 把账号拼成一句人话返回（原来是返回对象让框架转 JSON）
            // 返回文本的好处：内容完全可控，日志里也一眼能看懂工具到底给了模型什么
            return "账号 " + account.getUsername()
                    + "，状态：" + account.getStatus()
                    + "，密码是否过期：" + account.isPasswordExpired()
                    + "，令牌是否过期：" + account.isTokenExpired();
        } catch (AuthInternalClient.AuthClientException e) {
            // 失败返回中文错误证据文本，不抛异常、不编造账号状态
            return "查询账号失败：" + e.getMessage();
        } catch (Exception e) {
            // 异常不外抛：一抛 Agent 循环就断了；返回错误说明，模型还能换办法或如实汇报
            return "查询账号失败：" + e.getMessage();
        }
    }
}
