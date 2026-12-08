package com.lin.authservice;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// 真实登录业务服务入口：它产生的登录失败，就是 Agent 要排查的真实故障
@SpringBootApplication
@MapperScan("com.lin.authservice.mapper")
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}