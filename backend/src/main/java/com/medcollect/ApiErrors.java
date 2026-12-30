package com.medcollect;

import java.io.IOException;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> workflow(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message",
                DocumentReader.withDefault(error.getReason(), "请求未完成")));
    }

    @ExceptionHandler(CdssClient.RemoteFailure.class)
    ResponseEntity<Map<String, String>> cdss(CdssClient.RemoteFailure error) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> validation(MethodArgumentNotValidException error) {
        var field = error.getBindingResult().getFieldError();
        if (field == null) return ResponseEntity.badRequest().body(Map.of("message", "请核对输入内容"));
        String reason = friendlyValidation(field.getDefaultMessage());
        return ResponseEntity.badRequest().body(Map.of("message", "请核对输入内容：" + reason));
    }

    private static String friendlyValidation(String raw) {
        String message = Support.trim(raw);
        if (message.isEmpty()) return "字段格式不正确";
        if (message.contains("must not be blank") || message.contains("must not be empty")) return "必填项不能为空";
        if (message.contains("must not be null")) return "缺少必填项";
        if (message.contains("size must be between")) return "输入长度或数量超出允许范围";
        if (message.contains("must be greater than") || message.contains("must be less than")) return "数值超出允许范围";
        if (message.contains("must match")) return "格式不符合要求";
        return message;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest().body(Map.of("message", "请求内容格式无效，请检查后重试"));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    ResponseEntity<Map<String, String>> badParameter() {
        return ResponseEntity.badRequest().body(Map.of("message", "请求参数无效或缺失，请检查后重试"));
    }

    @ExceptionHandler({jakarta.validation.ConstraintViolationException.class, IOException.class})
    ResponseEntity<Map<String, String>> input(Exception error) {
        return ResponseEntity.badRequest().body(Map.of("message", "请核对输入内容或原件文件"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> uploadSize() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("message", DocumentReader.UPLOAD_SIZE_MESSAGE));
    }
}
