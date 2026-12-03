package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import com.lin.logindiagnosis.tool.AccountTool;
import com.lin.logindiagnosis.tool.LoginLogTool;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class AccountController {

    private final AccountTool accountTool;
    private final LoginLogTool loginLogTool;

    @GetMapping("/api/accounts/{username}")
    public Account getAccount(@PathVariable String username) {
        return accountTool.queryAccount(username);
    }

    @GetMapping("/api/accounts/{username}/logs")
    public List<LoginRecord> getLoginRecords(@PathVariable String username) {
        return loginLogTool.queryLoginRecords(username);
    }
}