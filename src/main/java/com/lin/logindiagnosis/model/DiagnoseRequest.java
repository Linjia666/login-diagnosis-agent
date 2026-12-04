package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 诊断接口的请求体：前端/Postman 发来的 JSON 会自动装进这个对象
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DiagnoseRequest {
    //用户编号
    private String userId;

    // 会话编号：同一个编号共享对话记忆，追问时要带同一个
    private String sessionId;

    // 用户的问题，例如：帮我看看 lisi 为什么登录失败
    private String question;
}