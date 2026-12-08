package com.lin.logindiagnosis;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("com.lin.logindiagnosis.mapper")
public class LoginDiagnosisAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(LoginDiagnosisAgentApplication.class, args);
    }

}