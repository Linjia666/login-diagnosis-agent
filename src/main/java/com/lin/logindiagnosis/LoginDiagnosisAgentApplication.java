package com.lin.logindiagnosis;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class LoginDiagnosisAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(LoginDiagnosisAgentApplication.class, args);
        System.out.println("env=[" + System.getenv("BIGMODEL_API_KEY") + "]");

    }

}
