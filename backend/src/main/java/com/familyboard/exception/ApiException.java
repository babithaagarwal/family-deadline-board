package com.familyboard.exception;

import org.springframework.http.HttpStatus;

/** Application exception carrying the public API error contract. */
public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String reason;
  private final Boolean retryable;

  public ApiException(HttpStatus status, String message) {
    this(status, message, null, null);
  }

  public ApiException(HttpStatus status, String message, String reason,
                      Boolean retryable) {
    super(message);
    this.status = status;
    this.reason = reason;
    this.retryable = retryable;
  }

  public static ApiException badRequest(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, message);
  }

  public static ApiException notFound(String message) {
    return new ApiException(HttpStatus.NOT_FOUND, message);
  }

  public static ApiException serviceUnavailable(String message) {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, message);
  }

  public HttpStatus status() { return status; }
  public String reason() { return reason; }
  public Boolean retryable() { return retryable; }
}
