package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.LoginRecord;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class LoginLogTool {

    private final FakeDataStore fakeDataStore;


    @Tool("查询指定账号的登录日志记录，包括每次登录的时间、成功或失败、失败原因码")
    public List<LoginRecord> queryLoginRecords(
            @P("要查询的用户名，例如 lisi") String username) {
        return fakeDataStore.findLoginRecords(username);
    }
}