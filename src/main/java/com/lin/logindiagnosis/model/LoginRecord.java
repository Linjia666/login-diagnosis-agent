package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class LoginRecord {

    private String username;
    private String loginTime;
    private boolean success;
    private String failReason;
}