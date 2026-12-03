package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import com.lin.logindiagnosis.model.Account;
import com.lin.logindiagnosis.model.LoginRecord;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// 工具层单元测试：不启动 Spring、不调大模型，只验数据和工具本身对不对
// 这种测试跑得快、结果稳定，是每次改代码后都应该跑一遍的回归网
class ToolTest {

    // 直接 new 出被测对象：工具类的构造器是 Lombok 生成的，正好派上用场
    private final FakeDataStore store = new FakeDataStore();
    private final AccountTool accountTool = new AccountTool(store);
    private final LoginLogTool loginLogTool = new LoginLogTool(store);

    // @Test：标记这是一个测试方法，IDEA 里点它左边的绿箭头就能单独跑
    @Test
    void lisi应该是锁定状态() {
        // 查 lisi 的账号
        Account account = accountTool.queryAccount("lisi");
        // 断言：查不到（null）就直接判失败
        assertNotNull(account);
        // 断言：状态必须是 LOCKED，否则测试变红报错
        assertEquals("LOCKED", account.getStatus());
    }

    @Test
    void wangwu应该是令牌过期() {
        Account account = accountTool.queryAccount("wangwu");
        assertNotNull(account);
        // isTokenExpired 就是 @Data 给 boolean 字段生成的读取方法，还记得吧
        assertTrue(account.isTokenExpired());
    }

    @Test
    void 不存在的账号应该返回null() {
        // 这是我们和 Agent 约定好的行为：查无此人返回 null，Agent 靠它判断“查无此账号”
        assertNull(accountTool.queryAccount("meiyou"));
    }

    @Test
    void lisi应该有两条输错密码的日志() {
        List<LoginRecord> records = loginLogTool.queryLoginRecords("lisi");
        // 从日志里数：失败原因码是 PASSWORD_WRONG 的有几条
        long wrongCount = records.stream()
                .filter(r -> "PASSWORD_WRONG".equals(r.getFailReason()))
                .count();
        // 应该是 2 条——这正是 Agent 回答“输错几次”时的数据来源，源头对了它才答得对
        assertEquals(2, wrongCount);
    }

    @Test
    void 查不到的人日志应该是空列表而不是null() {
        List<LoginRecord> records = loginLogTool.queryLoginRecords("meiyou");
        assertNotNull(records);
        assertTrue(records.isEmpty());
    }
}