package com.lin.logindiagnosis.task;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 4b SLA 阈值策略：阈值可配（application.properties），默认 >30 分钟临近、>2 小时超时
// 判定只用后端算出的 waiting_seconds，前端不推算；非 WAITING_HUMAN 一律 null
@Component
public class TaskSlaPolicy {

    public static final String NORMAL = "NORMAL";
    public static final String NEAR = "NEAR";
    public static final String OVERDUE = "OVERDUE";

    private final long nearSeconds;
    private final long overdueSeconds;

    public TaskSlaPolicy(@Value("${task.sla.near-seconds:1800}") long nearSeconds,
                         @Value("${task.sla.overdue-seconds:7200}") long overdueSeconds) {
        this.nearSeconds = Math.max(1L, nearSeconds);
        // 超时阈值不得小于临近阈值，配错时回退到临近阈值之上，避免出现永不超时
        this.overdueSeconds = overdueSeconds > this.nearSeconds ? overdueSeconds : this.nearSeconds + 1L;
    }

    // 五期监控页复用：对外暴露当前生效的超时阈值（秒），避免前端硬编码或重复读配置
    public long overdueSeconds() {
        return overdueSeconds;
    }

    // 计算 sla_level：<=临近秒=正常；临近秒<等待<=超时秒=临近；>超时秒=超时（严格大于，与“超过 30 分钟/超过 2 小时”口径一致）
    // waitingSeconds 为空（非等待人工）返回 null
    public String levelFor(Long waitingSeconds) {
        if (waitingSeconds == null) {
            return null;
        }
        long seconds = Math.max(0L, waitingSeconds);
        if (seconds > overdueSeconds) {
            return OVERDUE;
        }
        if (seconds > nearSeconds) {
            return NEAR;
        }
        return NORMAL;
    }
}
