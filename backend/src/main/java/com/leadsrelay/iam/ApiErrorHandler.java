package com.leadsrelay.iam;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiErrorHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException e) {
        return ResponseEntity.badRequest().body(Map.of("error", Map.of("code", "VALIDATION_FAILED", "message", e.getBindingResult().getFieldErrors().stream().findFirst()
            .map(field->field.getField()+" "+field.getDefaultMessage()).orElse("Request validation failed"))));
    }
}
