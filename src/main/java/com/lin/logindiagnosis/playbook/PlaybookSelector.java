package com.lin.logindiagnosis.playbook;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

// 剧本选择器：建任务时先做一次零成本初筛，用真实证据决定套哪本剧本
// 命中规则是双证据一致——账号上的标记和登录记录里的原因码对得上才算数；
// 对不上、或账号根本不存在，一律返回空，让调用方回退到模型自由计划，绝不硬套
@Component
@RequiredArgsConstructor
public class PlaybookSelector {

    private final FakeDataStore dataStore;
    private final PlaybookLibrary library;

    // 为目标账号选剧本：命中返回剧本编号 + 现成计划，没命中返回空
    public Optional<PlaybookMatch> select(String targetUsername) {
        Account account = dataStore.findByUsername(targetUsername);
        if (account == null) {
            return Optional.empty();
        }
        List<LoginRecord> records = dataStore.findLoginRecords(targetUsername);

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
    }

    // 登录记录里是否出现过某个失败原因码（字段名是 failReason，别写错）
    private boolean hasFailReason(List<LoginRecord> records, String code) {
        return records.stream().anyMatch(r -> code.equals(r.getFailReason()));
    }
}