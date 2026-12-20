package com.lin.logindiagnosis.console;

// 控制台业务异常：携带 HTTP 状态码与错误码，由 ConsoleExceptionAdvice 统一转为 {"error":code,"message":message}
public class ConsoleBizException extends RuntimeException {

    private final int status;
    private final String code;

    public ConsoleBizException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
