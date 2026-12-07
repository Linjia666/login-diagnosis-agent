package com.lin.logindiagnosis.playbook;

import com.lin.logindiagnosis.model.InvestigationPlan;
import com.lin.logindiagnosis.model.PlannedStep;
import org.springframework.stereotype.Component;

import java.util.List;

// 剧本库：每种常见故障一本写死的排查剧本（步骤模板）
// 剧本只用执行器认识的四个工具名，产出和计划员同一种 InvestigationPlan——
// 落库、执行、验收环节完全不用改，计划是谁写的对下游透明
@Component
public class PlaybookLibrary {

    // 剧本编号：以后会写进任务的 plan_source，事后能追溯这份计划出自哪本剧本
    public static final String ACCOUNT_LOCKED = "ACCOUNT_LOCKED";
    public static final String TOKEN_EXPIRED = "TOKEN_EXPIRED";
    public static final String PASSWORD_EXPIRED = "PASSWORD_EXPIRED";

    // 按剧本编号为目标账号生成计划；编号不认识时返回 null（防御，正常不会发生）
    public InvestigationPlan build(String playbookId, String username) {
        return switch (playbookId) {
            case ACCOUNT_LOCKED -> new InvestigationPlan(List.of(
                    step("查询 " + username + " 的账号状态，确认是否被锁定", "queryAccount",
                            "账号状态为 LOCKED"),
                    step("查询 " + username + " 的最近登录记录，还原被锁定的经过", "queryLoginRecords",
                            "先出现 PASSWORD_WRONG、最终 ACCOUNT_LOCKED 的失败记录"),
                    step("查询手册中的账号锁定策略（锁定时长、自动解锁与人工解锁流程）", "askHandbook",
                            "手册给出锁定策略与解锁办法"),
                    step("请运维在登录系统管理后台解锁账号 " + username, "HUMAN",
                            "账号状态恢复为 NORMAL")
            ));
            case TOKEN_EXPIRED -> new InvestigationPlan(List.of(
                    step("查询 " + username + " 的账号状态，确认令牌过期标记", "queryAccount",
                            "账号状态 NORMAL、令牌是否过期为 true"),
                    step("查询 " + username + " 的最近登录记录，确认令牌过期的失败痕迹", "queryLoginRecords",
                            "出现原因码 TOKEN_EXPIRED 的失败记录"),
                    step("查询手册中令牌有效期与重新登录的规定", "askHandbook",
                            "手册给出令牌有效期与处理办法")
            ));
            case PASSWORD_EXPIRED -> new InvestigationPlan(List.of(
                    step("查询 " + username + " 的账号状态，确认密码过期标记", "queryAccount",
                            "账号状态 NORMAL、密码是否过期为 true"),
                    step("查询 " + username + " 的最近登录记录，确认密码过期的失败痕迹", "queryLoginRecords",
                            "出现原因码 PASSWORD_EXPIRED 的失败记录"),
                    step("查询手册中密码有效期与重置流程的规定", "askHandbook",
                            "手册给出密码有效期与重置办法")
            ));
            default -> null;
        };
    }

    // 计划步的小工厂：三个字段一次写清（做什么、用什么工具、期望什么证据）
    private PlannedStep step(String action, String toolName, String expected) {
        return new PlannedStep(action, toolName, expected);
    }
}