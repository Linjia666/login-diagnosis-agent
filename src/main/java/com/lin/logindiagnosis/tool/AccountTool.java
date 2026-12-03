package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.List;

@Component
@RequiredArgsConstructor
public class AccountTool {

    private final FakeDataStore fakeDataStore;

    public Account queryAccount(String username) {
        return fakeDataStore.findByUsername(username);
    }

}