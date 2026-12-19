package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.model.LoginRecord;
import com.lin.logindiagnosis.service.AuthInternalClient;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

// 登录日志工具（进阶版）：参数校验、空结果明说、结果截断——只给模型最近的关键记录
@Component
@RequiredArgsConstructor
public class LoginLogTool {

    private final AuthInternalClient authInternalClient;

    // 最多返回给模型的记录条数：工具结果是要进上下文烧 token 的，
    // 真实系统里日志可能成千上万条，全量返回既贵又会淹没关键信息，必须截断
    private static final int MAX_RECORDS = 10;

    // 描述同样写清调用时机：诊断时和账号工具配合做交叉验证
    @Tool("查询指定账号的登录日志记录，包括每次登录的时间、成功或失败、失败原因码。诊断登录问题时调用本工具，与账号状态交叉验证失败原因")
    public String queryLoginRecords(
            @P("要查询的用户名，例如 lisi") String username) {
        // 参数校验：同账号工具，脏参数先挡在门口
        if (username == null || username.isBlank()) {
            return "参数错误：用户名不能为空";
        }
        try {
            // 客户端固定 limit=100 并按时间正序返回；总数按本地计数口径（取回条数）
            List<LoginRecord> records = authInternalClient.findLoginRecords(username);
            // 空结果要明说：返回空列表模型可能误读成“没问题”，明说“暂无记录”语义才准确
            if (records.isEmpty()) {
                return "账号 " + username.trim() + " 暂无登录记录";
            }
            // 截断：记录按时间从旧到新，只取最近 MAX_RECORDS 条给模型
            int total = records.size();
            List<LoginRecord> recent = records.subList(Math.max(0, total - MAX_RECORDS), total);
            StringBuilder sb = new StringBuilder();
            sb.append("共 ").append(total).append(" 条登录记录");
            if (total > MAX_RECORDS) {
                sb.append("，仅显示最近 ").append(MAX_RECORDS).append(" 条");
            }
            sb.append("：\n");
            for (LoginRecord record : recent) {
                sb.append(record.getLoginTime());
                sb.append(record.isSuccess() ? " 登录成功" : " 登录失败，原因码：" + record.getFailReason());
                sb.append("\n");
            }
            return sb.toString();
        } catch (AuthInternalClient.AuthClientException e) {
            // 失败返回中文错误证据文本，不抛异常、不编造数据
            return "查询登录记录失败：" + e.getMessage();
        } catch (Exception e) {
            // 异常不外抛，返回说明让模型如实汇报
            return "查询登录记录失败：" + e.getMessage();
        }
    }
}
