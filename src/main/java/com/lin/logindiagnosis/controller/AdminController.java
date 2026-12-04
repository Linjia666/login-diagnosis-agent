package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.data.FakeDataStore;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// 模拟的“登录系统管理后台”：注意——这不是 Agent 的接口，是另一个系统的接口
// 运维人员就是在这里动手解锁账号的；Agent 全程只读，只能事后复查到状态变化
// 现实中这两套系统分开部署，这里放在一个应用里只是为了演示闭环
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final FakeDataStore fakeDataStore;

    // 管理员解锁：把账号状态改回 NORMAL，返回是否成功
    @PostMapping("/unlock")
    public Map<String, Object> unlock(@RequestParam String username) {
        boolean ok = fakeDataStore.unlockAccount(username);
        return Map.of("username", username, "unlocked", ok);
    }
}