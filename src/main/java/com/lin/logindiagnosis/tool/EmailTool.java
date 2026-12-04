package com.lin.logindiagnosis.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

// 邮件通知工具：让诊断 Agent 能真的把通知发到指定邮箱，而不只是嘴上说说
@Component
@RequiredArgsConstructor
public class EmailTool {

    // Spring 的邮件发送器，pom 加了 starter-mail 后自动就有这个 Bean
    private final JavaMailSender mailSender;

    // 发件人地址：就是配置里登录 SMTP 的那个 QQ 邮箱，QQ 要求发件人必须和登录账号一致
    @Value("${spring.mail.username}")
    private String fromAddress;

    // @Tool：发送一封通知邮件
    // 收件地址、标题、正文都由 Agent 在调用时给出——地址应该来自长期记忆里用户交代过的偏好
    @Tool("发送通知邮件到指定邮箱地址")
    public String sendNotificationEmail(
            @P("收件人邮箱地址") String to,
            @P("邮件标题") String subject,
            @P("邮件正文") String content) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(content);
            mailSender.send(message);
            // 把结果如实告诉 Agent，它会在回答里向用户汇报“已通知”
            return "邮件已发送到 " + to;
        } catch (Exception e) {
            // 发送失败不要抛异常打断对话，把原因返回给 Agent，让它如实告诉用户
            return "邮件发送失败：" + e.getMessage();
        }
    }
}