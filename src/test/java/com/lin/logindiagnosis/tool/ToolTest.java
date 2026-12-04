package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.data.FakeDataStore;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

// 工具层单元测试：不启动 Spring、不调大模型，只验工具本身对不对
// 第 5 课工具返回值从对象改成了文本，测试的断言方式也随之改为“文本包含关键信息”
// 这种测试跑得快、结果稳定，是每次改代码后都应该跑一遍的回归网
class ToolTest {

    // 直接 new 出被测对象：工具类的构造器是 Lombok 生成的，正好派上用场
    private final FakeDataStore store = new FakeDataStore();
    private final AccountTool accountTool = new AccountTool(store);
    private final LoginLogTool loginLogTool = new LoginLogTool(store);

    // @Test：标记这是一个测试方法，IDEA 里点它左边的绿箭头就能单独跑
    @Test
    void lisi应该是锁定状态() {
        String result = accountTool.queryAccount("lisi");
        // 文本里必须包含 LOCKED，这正是 Agent 下结论的证据来源
        assertTrue(result.contains("LOCKED"), "实际返回：" + result);
    }

    @Test
    void wangwu应该是令牌过期() {
        String result = accountTool.queryAccount("wangwu");
        assertTrue(result.contains("令牌是否过期：true"), "实际返回：" + result);
    }

    @Test
    void 不存在的账号应该明确说未找到() {
        // 新契约：不再返回 null，而是明说“未找到账号”，Agent 靠这句话判断查无此人
        String result = accountTool.queryAccount("meiyou");
        assertTrue(result.contains("未找到账号"), "实际返回：" + result);
    }

    @Test
    void lisi的日志应该有两条输错密码记录() {
        String result = loginLogTool.queryLoginRecords("lisi");
        // 数一数返回文本里 PASSWORD_WRONG 出现了几次
        long wrongCount = result.split("PASSWORD_WRONG", -1).length - 1;
        assertEquals(2, wrongCount, "实际返回：" + result);
        // 总条数也要对：lisi 一共 3 条日志
        assertTrue(result.contains("共 3 条登录记录"), "实际返回：" + result);
    }

    @Test
    void 查不到的人应该明确说暂无记录() {
        // 新契约：不再返回空列表，而是明说“暂无登录记录”
        String result = loginLogTool.queryLoginRecords("meiyou");
        assertTrue(result.contains("暂无登录记录"), "实际返回：" + result);
    }

    @Test
    void 用户名为空应该被参数校验挡住() {
        // 第 5 课加的门口校验：空参数不许进数据层
        assertTrue(accountTool.queryAccount("").contains("参数错误"));
        assertTrue(loginLogTool.queryLoginRecords("  ").contains("参数错误"));
    }

    @Test
    void zhaoliu应该是密码过期() {
        String result = accountTool.queryAccount("zhaoliu");
        assertTrue(result.contains("密码是否过期：true"), "实际返回：" + result);
    }
}