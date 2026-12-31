package com.leadsrelay.iam;

import org.springframework.http.HttpStatus;

public final class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    final java.util.Map<String,Object> details;

    public ApiException(HttpStatus status, String code, String message) {
        this(status,code,message,java.util.Map.of());
    }
    public ApiException(HttpStatus status,String code,String message,java.util.Map<String,Object> details) {
        super(message);
        this.details=details;
        this.status = status;
        this.code = code;
    }
    public HttpStatus status() { return status; }
    public String code() { return code; }
}
