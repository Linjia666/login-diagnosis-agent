package com.lin.logindiagnosis.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class Account {

    private String username;
    private String status;
    //密码是否过期
    private boolean passwordExpired;
    //令牌是否过期（true/false）
    private boolean tokenExpired;


}