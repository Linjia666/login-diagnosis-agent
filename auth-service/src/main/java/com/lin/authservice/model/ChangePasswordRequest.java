package com.lin.authservice.model;

import lombok.Data;

// 改密请求：旧密码验明正身后才允许改；密码过期时这也是唯一的自救通道
@Data
public class ChangePasswordRequest {
    private String username;
    private String oldPassword;
    private String newPassword;
}