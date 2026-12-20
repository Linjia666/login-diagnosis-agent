package com.lin.logindiagnosis.console;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// 接口所需最小控制台角色：标注在控制器方法或类上，由 ConsoleAuthInterceptor 统一校验
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireRole {
    ConsoleRole value();
}
