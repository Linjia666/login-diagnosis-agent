package com.lin.logindiagnosis.runtime;

// 守卫的裁决：放行 / 拒绝本步（任务继续） / 拒绝并停整个任务（预算类）
public record GuardResult(boolean allowed, boolean stopTask, String reason) {

    public static GuardResult allow() { return new GuardResult(true, false, ""); }

    // 拒绝这一步，任务继续（工具没登记、越权这类单步问题）
    public static GuardResult denyStep(String reason) { return new GuardResult(false, false, reason); }

    // 拒绝并停下整个任务（预算耗尽，继续跑也没意义）
    public static GuardResult denyStopTask(String reason) { return new GuardResult(false, true, reason); }
}