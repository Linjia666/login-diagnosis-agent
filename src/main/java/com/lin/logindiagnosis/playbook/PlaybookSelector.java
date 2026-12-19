package com.lin.logindiagnosis.playbook;

import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import com.lin.logindiagnosis.service.AuthInternalClient;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

// 剧本选择器：建任务时先做一次零成本初筛，用真实证据决定套哪本剧本
// 命中规则是双证据一致——账号上的标记和登录记录里的原因码对得上才算数；
// 对不上、或账号根本不存在，一律返回空，让调用方回退到模型自由计划，绝不硬套
@Component
@RequiredArgsConstructor
public class PlaybookSelector {

    private static final Logger log = LoggerFactory.getLogger(PlaybookSelector.class);

    private final AuthInternalClient authInternalClient;
    private final PlaybookLibrary library;

    // 为目标账号选剧本：命中返回剧本编号 + 现成计划，没命中返回空
    // auth 不可达或账号不存在时回退 LLM_FREE 并打 WARN，不让建单流程崩掉
    public Optional<PlaybookMatch> select(String targetUsername) {
        try {
            Account account = authInternalClient.findAccount(targetUsername);
            if (account == null) {
                log.warn("选剧本回退 LLM_FREE：账号不存在 targetUsername={}", targetUsername);
                return Optional.empty();
            }
            List<LoginRecord> records = authInternalClient.findLoginRecords(targetUsername);

            String playbookId = null;
            if ("LOCKED".equals(account.getStatus()) && hasFailReason(records, "ACCOUNT_LOCKED")) {
                playbookId = PlaybookLibrary.ACCOUNT_LOCKED;
            } else if (account.isTokenExpired() && hasFailReason(records, "TOKEN_EXPIRED")) {
                playbookId = PlaybookLibrary.TOKEN_EXPIRED;
            } else if (account.isPasswordExpired() && hasFailReason(records, "PASSWORD_EXPIRED")) {
                playbookId = PlaybookLibrary.PASSWORD_EXPIRED;
            }
            if (playbookId == null) {
                return Optional.empty();
            }
            return Optional.of(new PlaybookMatch(playbookId, library.build(playbookId, targetUsername)));
        } catch (AuthInternalClient.AuthClientException | RuntimeException e) {
            // 兜底非受检异常（如 base-url 配置非法导致 URI 构造失败）：同样回退，不让建单崩掉
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("选剧本回退 LLM_FREE：登录服务不可用 targetUsername={}，原因：{}",
                    targetUsername, reason);
            return Optional.empty();
        }
    }

    // 登录记录里是否出现过某个失败原因码（字段名是 failReason，别写错）
    private boolean hasFailReason(List<LoginRecord> records, String code) {
        return records.stream().anyMatch(r -> code.equals(r.getFailReason()));
    }
}
