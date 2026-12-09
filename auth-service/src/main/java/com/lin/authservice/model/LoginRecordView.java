package com.lin.authservice.model;

import lombok.Data;

import java.time.LocalDateTime;

// 内部接口返回的登录记录视图：字段与主工程 LoginRecord 对齐（loginTime/success/failReason），另带 tokenId 证据关联
@Data
public class LoginRecordView {
    private LocalDateTime loginTime;
    private boolean success;
    private String failReason;
    private String tokenId;
}