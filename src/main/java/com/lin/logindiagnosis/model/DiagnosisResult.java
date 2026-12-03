package com.lin.logindiagnosis.model;

import dev.langchain4j.model.output.structured.Description;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

// 诊断结果的结构定义：Agent 不再返回一大段文字，而是按这个结构填空
// LangChain4j 会自动把这个结构翻译成对模型的要求，再把模型回的 JSON 解析回这个对象
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DiagnosisResult {

    // @Description：写给模型看的字段说明，告诉它这个字段该填什么
    @Description("一句话说明登录失败的根本原因，例如：账号已被锁定")
    private String conclusion;

    @Description("支撑结论的证据列表，每条一个关键数据，例如：账号状态为 LOCKED")
    private List<String> evidence;

    @Description("给运维人员的具体处理建议，例如：核实身份后在管理后台解锁账号")
    private String suggestion;
}