package com.lin.logindiagnosis.console;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

// 控制台业务异常统一响应：{"error":"CODE","message":"中文说明"}，状态码按业务语义
@RestControllerAdvice
public class ConsoleExceptionAdvice {

    @ExceptionHandler(ConsoleBizException.class)
    public ResponseEntity<Map<String, Object>> handleBiz(ConsoleBizException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.code());
        body.put("message", e.getMessage());
        return ResponseEntity.status(e.status()).body(body);
    }
}
