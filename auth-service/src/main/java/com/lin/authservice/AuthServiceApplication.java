package com.lin.authservice;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

// 真实登录业务服务入口：它产生的登录失败，就是 Agent 要排查的真实故障
// @EnableScheduling：开启定时任务，供 LoginEventSender 异步投递登录失败事件
@SpringBootApplication
@EnableScheduling
@MapperScan("com.lin.authservice.mapper")
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}