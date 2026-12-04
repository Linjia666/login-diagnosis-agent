package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 计划中的一步：做什么、用什么工具、期望看到什么证据
// 这是计划员（模型）返回的结构，所以用普通 @Data 类配合结构化输出
@Data
@AllArgsConstructor
@NoArgsConstructor
public class PlannedStep {

    // 这一步要做什么，如“查询 lisi 的账号状态”
    private String action;

    // 用哪个工具执行：queryAccount / queryLoginRecords / askHandbook / HUMAN（人工步）
    private String toolName;

    // 期望看到什么证据，如“账号状态是否为 LOCKED”——执行后拿真实证据和它对照
    private String expected;
}