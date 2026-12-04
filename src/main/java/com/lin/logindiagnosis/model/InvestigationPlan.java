package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

// 一份完整的排查计划：就是一串有序的计划步
@Data
@AllArgsConstructor
@NoArgsConstructor
public class InvestigationPlan {

    // 计划步列表，顺序就是执行顺序
    private List<PlannedStep> steps;
}