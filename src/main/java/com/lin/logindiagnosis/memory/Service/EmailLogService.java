package com.lin.logindiagnosis.memory.Service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// 邮件发送日志服务：通知邮件的每一次发送、失败、防重跳过都落一行到 email_log
// 两个职责：①记账（审计）②给防重判断提供依据（查最近窗口内有没有成功发过）
@Service
@RequiredArgsConstructor
public class EmailLogService {

    private final JdbcTemplate jdbcTemplate;

    // 记一行日志：状态 SENT / FAILED / SKIPPED_DUPLICATE，detail 存发送结果原文或跳过原因
    public void record(String userId, String recipient, String subject,
                       String conclusionExcerpt, String status, String detail) {
        jdbcTemplate.update(
                "INSERT INTO email_log (user_id, recipient, subject, conclusion_excerpt, status, detail) VALUES (?, ?, ?, ?, ?, ?)",
                userId, recipient, subject, truncate(conclusionExcerpt), status, truncate(detail));
    }

    // 防重判断：窗口（分钟）内，这个用户往这个邮箱成功发过通知没有
    // 只认 SENT：失败的不算数，下次照常重试，别让一次抖动把通知吞了
    public boolean hasSentRecently(String userId, String recipient, int windowMinutes) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM email_log WHERE user_id = ? AND recipient = ? AND status = 'SENT' AND created_at > NOW() - INTERVAL ? MINUTE",
                Integer.class, userId, recipient, windowMinutes);
        return count != null && count > 0;
    }

    // 表里这两列是 VARCHAR(500)，超长直接截断，别让一条长异常信息把记账本身搞挂
    private String truncate(String text) {
        if (text == null || text.length() <= 500) {
            return text;
        }
        return text.substring(0, 500);
    }
}