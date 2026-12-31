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
        var error=new java.util.LinkedHashMap<>(e.details);
        error.put("code",e.code()); error.put("message",e.getMessage());
        return ResponseEntity.status(e.status()).body(Map.of("error",error));
    }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<?> data(org.springframework.dao.DataAccessException e) {
        var restriction=EntitlementService.restriction(e);
        if(restriction!=null) return api(restriction);
        throw e;
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException e) {
        return ResponseEntity.badRequest().body(Map.of("error", Map.of("code", "VALIDATION_FAILED", "message", e.getBindingResult().getFieldErrors().stream().findFirst()
            .map(field->field.getField()+" "+field.getDefaultMessage()).orElse("Request validation failed"))));
    }
}
