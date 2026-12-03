package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.LoginRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class LoginLogTool {

    private final FakeDataStore fakeDataStore;

    public List<LoginRecord> queryLoginRecords(String username) {
        return fakeDataStore.findLoginRecords(username);
    }
}