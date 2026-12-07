package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 步后判断：一步执行完，模型看着证据给出的判断和下一步决策（Agent Loop 的决策点）
@Data
@AllArgsConstructor
@NoArgsConstructor
public class StepJudgment {

    // 本步判断：一句话说清证据说明了什么
    private String finding;

    // 下一步决策：CONTINUE 按计划继续；FINISH 后续步失去意义、提前收尾；INSERT_STEP 在当前步后插入一步补充排查
    private String decision;

    // INSERT_STEP 专用：要插入的工具名（必须是已登记工具），其余决策为空
    private String newToolName;

    // INSERT_STEP 专用：新步的动作描述
    private String newAction;

    // INSERT_STEP 专用：新步的期望证据
    private String newExpected;

    // 决策理由：FINISH / INSERT_STEP 时说明为什么，CONTINUE 可空
    private String reason;
}