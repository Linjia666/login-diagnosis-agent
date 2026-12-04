package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

// 步后判断：一步执行完，模型看着证据给出的判断和下一步决策
@Data
@AllArgsConstructor
@NoArgsConstructor
public class StepJudgment {

    // 本步判断：一句话说清证据说明了什么
    private String finding;

    // 下一步决策：CONTINUE 继续按计划走；FINISH_EARLY 证据已足够（或对象不存在），跳过剩余步直接收尾
    private String nextAction;
}