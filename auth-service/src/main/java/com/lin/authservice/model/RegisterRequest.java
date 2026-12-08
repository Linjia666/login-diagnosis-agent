package com.lin.authservice.model;

import lombok.Data;

// 注册请求体（@Data 自动生成 getter/setter，JSON 反序列化靠 setter 填字段）
@Data
public class RegisterRequest {
    private String username;
    private String password;
}