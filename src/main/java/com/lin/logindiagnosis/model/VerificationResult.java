package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 验收结果：问题是否解决、最终结论、未完成事项——收尾报告的三个字段
@Data
@AllArgsConstructor
@NoArgsConstructor
public class VerificationResult {

    // 问题是否已解决：只认复查证据，不认“应该处理好了”
    private boolean resolved;

    // 最终结论：基于全部证据链的一段话
    private String conclusion;

    // 未完成事项：没有就写“无”；有就逐条写清还差什么
    private String openItems;
}