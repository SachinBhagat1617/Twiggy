package com.twiggy.orderingService.controller;

import com.twiggy.orderingService.dto.ErrorResponse;
import com.twiggy.orderingService.service.OrderingException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class OrderingErrorAdvice {
    @ExceptionHandler(OrderingException.class)
    ResponseEntity<ErrorResponse> orderingError(OrderingException error) {
        return ResponseEntity.status(error.httpStatus()).body(new ErrorResponse(error.code(), error.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
    ResponseEntity<ErrorResponse> invalidRequest() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_REQUEST", "Provide valid ordering fields"));
    }
}
