package com.lin.logindiagnosis.service;

import com.lin.logindiagnosis.config.EventAsyncConfig;
import com.lin.logindiagnosis.mapper.LoginEventMapper;
import com.lin.logindiagnosis.task.TaskExecutor;
import com.lin.logindiagnosis.task.TaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 登录失败事件的自动处理：把 process_status 从 RECEIVED 推进到终态。
 *
 * 规则全部写死在代码里（不做成配置）：
 * 1. ACCOUNT_LOCKED / TOKEN_EXPIRED / PASSWORD_EXPIRED → 建排查任务；建单成功置 TASK_CREATED 并回填 task_id；
 *    任务计划是剧本（plan_source 以 PLAYBOOK 开头）才自动异步 execute，LLM_FREE 只建不执行。
 * 2. PASSWORD_WRONG / USER_NOT_FOUND / ACCOUNT_DISABLED / ACCOUNT_EXPIRED → 不建单，置 IGNORED。
 * 3. 防风暴：同 username + 同 fail_reason 已有事件挂着未完结任务（状态不是 CONCLUDED / BUDGET_EXCEEDED），
 *    把本事件 task_id 指向那个任务，不新建。
 * 4. 建单过程异常 → CREATE_FAILED + process_error，不冒泡到接收接口。
 * 5. 规则外的 fail_reason 按 IGNORED 落库并打 WARN，避免永久停在 RECEIVED。
 *
 * 并发：processOne 加 synchronized（单机锁）——receive、启动扫描、reprocess 会并发处理同一事件，
 * 「查 task_id 为空 → 建单」不是原子的，锁内重新读一次库再决定，保证同一事件不会重复建单。
 */
@Service
public class LoginEventProcessor implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LoginEventProcessor.class);

    // 建单类失败原因（写死）
    private static final Set<String> TASK_REASONS =
            Set.of("ACCOUNT_LOCKED", "TOKEN_EXPIRED", "PASSWORD_EXPIRED");

    // 只记录不建单的失败原因（写死）
    private static final Set<String> IGNORE_REASONS =
            Set.of("PASSWORD_WRONG", "USER_NOT_FOUND", "ACCOUNT_DISABLED", "ACCOUNT_EXPIRED");

    // 自动建单的提单人：事件由系统触发，不是某个用户发起
    private static final String SYSTEM_USER_ID = "system";

    // process_error 列宽 500，写入前截断
    private static final int PROCESS_ERROR_MAX_LENGTH = 500;

    // 单次扫描上限：启动/重处理是小批量重放，不一口气拉全表
    private static final int BATCH_LIMIT = 500;

    private final LoginEventMapper loginEventMapper;
    private final TaskService taskService;
    private final TaskExecutor taskExecutor;
    private final ThreadPoolTaskExecutor eventAutoTaskExecutor;

    public LoginEventProcessor(LoginEventMapper loginEventMapper,
                               TaskService taskService,
                               TaskExecutor taskExecutor,
                               @Qualifier(EventAsyncConfig.EXECUTOR_BEAN) ThreadPoolTaskExecutor eventAutoTaskExecutor) {
        this.loginEventMapper = loginEventMapper;
        this.taskService = taskService;
        this.taskExecutor = taskExecutor;
        this.eventAutoTaskExecutor = eventAutoTaskExecutor;
    }

    // 处理结果：建单（含复用）、忽略、建单失败、跳过（已挂任务或状态不再需要处理）
    public enum ProcessOutcome {
        TASK_CREATED, IGNORED, CREATE_FAILED, SKIPPED
    }

    /**
     * 启动时自动扫一遍未处理事件：提交到异步线程池，不阻塞应用启动完成。
     * 与 /api/events/reprocess 共用 reprocessPending()，不写两份逻辑。
     */
    @Override
    public void run(ApplicationArguments args) {
        eventAutoTaskExecutor.submit(() -> {
            try {
                Map<String, Object> summary = reprocessPending();
                log.info("启动扫描未处理事件完成：{}", summary);
            } catch (Exception e) {
                log.warn("启动扫描未处理事件异常：{}", describeException(e));
            }
        });
    }

    /**
     * 异步处理一条事件：接收接口（receive 返回 NEW 后）调这个，立即返回、不堵 2xx。
     * 处理本身走同步的 processOne（加锁），失败只记日志——事件状态已由 processOne 自己落库。
     */
    public void submitProcess(String eventId) {
        eventAutoTaskExecutor.submit(() -> {
            try {
                processOne(eventId);
            } catch (Exception e) {
                log.warn("事件异步处理异常 eventId={}：{}", eventId, describeException(e));
            }
        });
    }

    /**
     * 重处理：扫描 process_status IN (RECEIVED, CREATE_FAILED) 且 task_id IS NULL 的事件，逐条套用规则。
     * 返回本次处理条数与各结果计数；task_id 非空的事件一律跳过（幂等）。
     */
    public Map<String, Object> reprocessPending() {
        List<Map<String, Object>> events = loginEventMapper.selectUnprocessed(BATCH_LIMIT);
        int taskCreated = 0;
        int ignored = 0;
        int createFailed = 0;
        for (Map<String, Object> event : events) {
            String eventId = (String) event.get("event_id");
            ProcessOutcome outcome = processOne(eventId);
            if (outcome == ProcessOutcome.TASK_CREATED) {
                taskCreated++;
            } else if (outcome == ProcessOutcome.IGNORED) {
                ignored++;
            } else if (outcome == ProcessOutcome.CREATE_FAILED) {
                createFailed++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", taskCreated + ignored + createFailed);
        summary.put("task_created", taskCreated);
        summary.put("ignored", ignored);
        summary.put("create_failed", createFailed);
        return summary;
    }

    /**
     * 同步处理单条事件：锁内重新读库，已挂任务/状态不需处理就跳过，然后按规则落状态。
     * 永不向外抛异常：建单/回写失败都转成 CREATE_FAILED（连回写也失败时只打日志，事件留在原地等下次扫描）。
     */
    public synchronized ProcessOutcome processOne(String eventId) {
        Map<String, Object> event = loginEventMapper.selectByEventId(eventId);
        if (event == null) {
            return ProcessOutcome.SKIPPED;
        }
        // 幂等：已挂任务的事件一律跳过（并发时后拿到锁的一方会走到这里）
        if (event.get("task_id") != null) {
            return ProcessOutcome.SKIPPED;
        }
        String processStatus = (String) event.get("process_status");
        if (!"RECEIVED".equals(processStatus) && !"CREATE_FAILED".equals(processStatus)) {
            return ProcessOutcome.SKIPPED;
        }
        long id = ((Number) event.get("id")).longValue();
        String username = (String) event.get("username");
        String failReason = (String) event.get("fail_reason");
        String traceId = (String) event.get("trace_id");

        try {
            if (IGNORE_REASONS.contains(failReason)) {
                loginEventMapper.markIgnored(id);
                log.info("事件按规则不建单 eventId={} username={} failReason={} -> IGNORED",
                        eventId, username, failReason);
                return ProcessOutcome.IGNORED;
            }
            if (!TASK_REASONS.contains(failReason)) {
                // 规则外的原因码：按 IGNORED 记录并告警，不让它永远停在 RECEIVED
                loginEventMapper.markIgnored(id);
                log.warn("事件 fail_reason 未在规则内，按 IGNORED 记录 eventId={} username={} failReason={}",
                        eventId, username, failReason);
                return ProcessOutcome.IGNORED;
            }

            // 防风暴：同 username + 同 fail_reason 已有未完结任务就复用，不新建
            Long activeTaskId = loginEventMapper.selectActiveTaskId(username, failReason);
            if (activeTaskId != null) {
                loginEventMapper.markTaskCreated(id, activeTaskId);
                log.info("防风暴命中：复用未完结任务 eventId={} username={} failReason={} taskId={}",
                        eventId, username, failReason, activeTaskId);
                return ProcessOutcome.TASK_CREATED;
            }

            // 建单走现有 TaskService（内部 PlaybookSelector 选剧本，未命中回退 LLM 自由规划，plan_source 落库）
            String problem = "[自动建单] 用户 " + username + " 登录失败 " + failReason
                    + "（event_id=" + eventId + "，trace_id=" + traceId + "）";
            Map<String, Object> task = taskService.createTaskWithPlan(SYSTEM_USER_ID, username, problem);
            long taskId = ((Number) task.get("id")).longValue();
            loginEventMapper.markTaskCreated(id, taskId);
            String planSource = (String) task.get("plan_source");
            log.info("事件自动建单成功 eventId={} username={} taskId={} planSource={}",
                    eventId, username, taskId, planSource);

            // 只有剧本计划才自动执行：异步提交，不阻塞当前流程；执行异常只记日志，任务状态由任务系统自己承载
            if (planSource != null && planSource.startsWith("PLAYBOOK")) {
                eventAutoTaskExecutor.submit(() -> {
                    try {
                        taskExecutor.execute(taskId);
                    } catch (Exception e) {
                        log.warn("自动执行任务异常 taskId={}：{}", taskId, describeException(e));
                    }
                });
            }
            // 注：LLM_FREE 只建不执行。TaskExecutor.execute() 入口守卫只接受 INVESTIGATING，
            // 而 createTaskWithPlan 结束时状态已是 INVESTIGATING，这里保持不动——不落回 CREATED，
            // 否则会造出一个 execute 永远拒绝的「死状态」
            return ProcessOutcome.TASK_CREATED;
        } catch (Exception e) {
            String error = truncate(describeException(e), PROCESS_ERROR_MAX_LENGTH);
            log.warn("事件自动处理失败 eventId={} username={} failReason={}：{}",
                    eventId, username, failReason, error);
            try {
                loginEventMapper.markCreateFailed(id, error);
            } catch (Exception writeError) {
                // 连回写也失败（如数据库瞬断）：只能打日志，事件留在原状态等下次扫描
                log.warn("回写 CREATE_FAILED 失败 eventId={}：{}", eventId, describeException(writeError));
            }
            return ProcessOutcome.CREATE_FAILED;
        }
    }

    /**
     * 从异常链里取有诊断价值的描述：沿 cause 找第一个 message 非空的异常，用「类名: message」；
     * 整条链都没 message 时退化成类名链（如 ConnectException <- ClosedChannelException）。
     */
    private String describeException(Throwable e) {
        StringBuilder chain = new StringBuilder();
        String previous = null;
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < 10) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return current.getClass().getSimpleName() + ": " + message.trim();
            }
            String name = current.getClass().getSimpleName();
            if (!name.equals(previous)) {
                if (chain.length() > 0) {
                    chain.append(" <- ");
                }
                chain.append(name);
                previous = name;
            }
            Throwable cause = current.getCause();
            current = (cause == current) ? null : cause;
        }
        return chain.toString();
    }

    // 截断到列宽
    private String truncate(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        return text.length() > maxLength ? text.substring(0, maxLength) : text;
    }
}
