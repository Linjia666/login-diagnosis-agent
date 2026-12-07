package com.lin.logindiagnosis.playbook;

import com.lin.logindiagnosis.model.InvestigationPlan;

// 选剧本的结果：命中了哪个剧本 + 按该剧本生成的现成计划
// 没命中时选择器返回空，调用方回退到模型自由计划，所以不存在"空计划"这种状态
public record PlaybookMatch(String playbookId, InvestigationPlan plan) {
}