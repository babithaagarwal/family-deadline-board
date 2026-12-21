package com.familyboard.exception;

import com.familyboard.dto.ErrorResponse;
import jakarta.validation.ConstraintViolationException;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Converts service and validation failures to the OpenAPI error shape. */
@RestControllerAdvice
public class GlobalExceptionHandler {
  private static final Logger log =
      LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ErrorResponse> api(ApiException ex) {
    return ResponseEntity.status(ex.status())
        .body(new ErrorResponse(ex.getMessage(), ex.reason(), ex.retryable()));
  }

  @ExceptionHandler(ResponseStatusException.class)
  ResponseEntity<ErrorResponse> responseStatus(ResponseStatusException ex) {
    String message = ex.getReason() == null || ex.getReason().isBlank()
        ? ex.getStatusCode().toString() : ex.getReason();
    return ResponseEntity.status(ex.getStatusCode())
        .body(new ErrorResponse(message, null, null));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ResponseEntity<ErrorResponse> noResource(NoResourceFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(new ErrorResponse("Not found", null, null));
  }

  @ExceptionHandler(NoSuchElementException.class)
  ResponseEntity<ErrorResponse> notFound(NoSuchElementException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(new ErrorResponse("Not found", null, null));
  }

  @ExceptionHandler({
      MethodArgumentNotValidException.class,
      ConstraintViolationException.class,
      HttpMessageNotReadableException.class,
      MethodArgumentTypeMismatchException.class,
      IllegalArgumentException.class
  })
  ResponseEntity<ErrorResponse> badRequest(Exception ex) {
    String message = "Invalid request";
    if (ex instanceof MethodArgumentNotValidException invalid
        && invalid.getBindingResult().getFieldError() != null
        && invalid.getBindingResult().getFieldError().getDefaultMessage() != null) {
      message = invalid.getBindingResult().getFieldError().getDefaultMessage();
    } else if (ex instanceof ConstraintViolationException invalid
        && !invalid.getConstraintViolations().isEmpty()) {
      message = invalid.getConstraintViolations().iterator().next().getMessage();
    } else if (ex instanceof IllegalArgumentException
        && ex.getMessage() != null && !ex.getMessage().isBlank()) {
      message = ex.getMessage();
    }
    return ResponseEntity.badRequest()
        .body(new ErrorResponse(message, null, null));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ErrorResponse> unexpected(Exception ex) {
    log.error("Unhandled API error", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(new ErrorResponse("Something went wrong", null, null));
  }
}
