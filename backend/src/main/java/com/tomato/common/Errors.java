package com.tomato.common;

import java.util.List;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Every error leaves the API as {"error":{"code","message","details"}}. */
@RestControllerAdvice
public class Errors {
    public static Map<String, Object> body(String code, String message, Object details) {
        return Map.of("error", Map.of("code", code, "message", message, "details", details));
    }

    private static ResponseEntity<Object> reply(HttpStatusCode s, String code, String message, Object details) {
        return ResponseEntity.status(s).contentType(MediaType.APPLICATION_JSON).body(body(code, message, details));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Object> api(ApiException e) { return reply(e.status, e.code, e.getMessage(), List.of()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Object> invalid(MethodArgumentNotValidException e) {
        var details = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage()).toList();
        return reply(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request is invalid", details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Object> unreadable(Exception e) {
        return reply(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request body is not valid JSON for this endpoint", List.of());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> other(Exception e) {
        if (e instanceof ErrorResponse er) {
            return reply(er.getStatusCode(), "REQUEST_ERROR", String.valueOf(er.getBody().getDetail()), List.of());
        }
        LoggerFactory.getLogger(Errors.class).error("Unhandled error", e);
        return reply(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Something went wrong", List.of());
    }
}
