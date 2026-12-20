package com.lin.logindiagnosis.console;

import com.lin.logindiagnosis.mapper.ConsoleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

// 控制台管理员种子：sys_user 为空时，从环境变量 CONSOLE_ADMIN_USERNAME（缺省 admin）与 CONSOLE_ADMIN_PASSWORD 创建 ADMIN
// 密码变量缺失/空白时明确报错拒绝启动（绝不用默认弱口令兜底）；日志只打用户名与角色，不打印密码
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ConsoleAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ConsoleAdminBootstrap.class);

    private final ConsoleMapper consoleMapper;
    private final ConsoleAuthService consoleAuthService;

    public ConsoleAdminBootstrap(ConsoleMapper consoleMapper,
                                ConsoleAuthService consoleAuthService) {
        this.consoleMapper = consoleMapper;
        this.consoleAuthService = consoleAuthService;
    }

    @Override
    public void run(ApplicationArguments args) {
        int existing = consoleMapper.countUsers();
        if (existing > 0) {
            log.info("控制台用户表已有 {} 个用户，跳过管理员种子创建", existing);
            return;
        }
        // 用户名只认环境变量 CONSOLE_ADMIN_USERNAME（缺省 admin），不回退到配置文件属性
        String usernameRaw = System.getenv("CONSOLE_ADMIN_USERNAME");
        String username = usernameRaw == null || usernameRaw.isBlank() ? "admin" : usernameRaw.trim();
        // 密码只认环境变量 CONSOLE_ADMIN_PASSWORD：缺失/空白明确拒绝启动，绝不回退配置属性或默认弱口令
        String password = System.getenv("CONSOLE_ADMIN_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("控制台管理员种子创建失败：环境变量 CONSOLE_ADMIN_PASSWORD 未配置，拒绝使用默认弱口令启动");
        }
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("username", username);
        param.put("passwordHash", consoleAuthService.encodePassword(password));
        param.put("role", ConsoleRole.ADMIN.name());
        consoleMapper.insertUser(param);
        log.info("控制台管理员种子已创建：username={} role=ADMIN（密码已 BCrypt 入库，不打印密码）", username);
    }
}
