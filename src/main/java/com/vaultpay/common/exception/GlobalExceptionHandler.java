package com.vaultpay.common.exception;

import com.vaultpay.common.dto.ApiResponse;
import com.vaultpay.common.logging.MdcKeys;
import com.vaultpay.common.logging.SensitiveFieldNames;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(BusinessException ex, HttpServletRequest request) {
        log.warn("Business exception: {} (code={})", ex.getMessage(), ex.getErrorCode());
        return ResponseEntity
                .status(ex.getStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ex.getMessage())
                        .errorCode(ex.getErrorCode().name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    /**
     * Two concurrent requests with the same idempotency key both pass the "already exists?" check and
     * the loser trips the unique index. Report that as a duplicate (the client retries and receives the
     * original transaction) instead of an opaque 500.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        String detail = String.valueOf(ex.getMostSpecificCause().getMessage());
        boolean duplicateKey = detail.contains("idempotency_key") || detail.contains("transactions_reference_key");
        boolean uniqueViolation = duplicateKey || isUniqueViolation(ex);
        if (!uniqueViolation) {
            return handleGenericException(ex, request);
        }
        log.warn("Duplicate idempotency key rejected at the database: {}", request.getRequestURI());
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(duplicateKey
                                ? "A request with this idempotency key is already being processed. Retry to fetch the result."
                                : "This resource already exists.")
                        .errorCode((duplicateKey ? ErrorCode.DUPLICATE_TRANSACTION : ErrorCode.CONFLICT).name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    /** PostgreSQL SQLSTATE 23505: two concurrent registrations raced past the "already exists" check. */
    private static boolean isUniqueViolation(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    @ExceptionHandler(UsernameNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleUsernameNotFoundException(
            UsernameNotFoundException ex, HttpServletRequest request) {
        log.warn("Authentication failed: {}", ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Invalid credentials")
                        .errorCode(ErrorCode.UNAUTHORIZED.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadCredentialsException(
            BadCredentialsException ex, HttpServletRequest request) {
        log.warn("Bad credentials: {}", ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Invalid credentials")
                        .errorCode(ErrorCode.UNAUTHORIZED.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    /** A malformed query/path parameter is the caller's mistake: 400, not 500. */
    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> handleBadParameter(Exception ex, HttpServletRequest request) {
        String name = ex instanceof org.springframework.web.method.annotation.MethodArgumentTypeMismatchException mismatch
                ? mismatch.getName()
                : ((org.springframework.web.bind.MissingServletRequestParameterException) ex).getParameterName();
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Invalid or missing parameter: " + name)
                        .errorCode(ErrorCode.VALIDATION_ERROR.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    @ExceptionHandler(DisabledException.class)
    public ResponseEntity<ApiResponse<Void>> handleDisabledException(
            DisabledException ex, HttpServletRequest request) {
        log.warn("Login attempt on disabled account: {}", ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Account is disabled. Please contact support.")
                        .errorCode(ErrorCode.UNAUTHORIZED.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    @ExceptionHandler(LockedException.class)
    public ResponseEntity<ApiResponse<Void>> handleLockedException(
            LockedException ex, HttpServletRequest request) {
        log.warn("Login attempt on locked account: {}", ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Account is suspended. Please contact support.")
                        .errorCode(ErrorCode.ACCOUNT_LOCKED.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleValidationException(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fieldErrors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach(error -> {
            String fieldName = ((FieldError) error).getField();
            String errorMessage = error.getDefaultMessage();
            if (SensitiveFieldNames.isSensitive(fieldName)) {
                errorMessage = "Invalid value";
            }
            fieldErrors.put(fieldName, errorMessage);
        });
        log.warn("Validation failed for {} field(s) on {}", fieldErrors.size(), request.getRequestURI());
        ApiResponse<Map<String, String>> response = ApiResponse.<Map<String, String>>builder()
                .success(false)
                .message("Validation failed")
                .errorCode(ErrorCode.VALIDATION_ERROR.name())
                .data(fieldErrors)
                .details(Map.of("fields", fieldErrors))
                .path(request.getRequestURI())
                .requestId(MDC.get(MdcKeys.REQUEST_ID))
                .build();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGenericException(Exception ex, HttpServletRequest request) {
        log.error("Unexpected error: ", ex);
        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("An unexpected error occurred")
                        .errorCode(ErrorCode.INTERNAL_ERROR.name())
                        .path(request.getRequestURI())
                        .requestId(MDC.get(MdcKeys.REQUEST_ID))
                        .build());
    }
}
