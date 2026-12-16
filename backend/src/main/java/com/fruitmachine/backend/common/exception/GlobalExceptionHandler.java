package com.fruitmachine.backend.common.exception;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.error.ErrorResponses;
import com.fruitmachine.backend.common.error.FieldErrorItem;
import com.fruitmachine.backend.common.error.ValidationCodes;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Every error of the MVC layer (issue #147: each with a stable code, params and coded field errors). */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
    /** Unique rules → the request field they guard (names as PostgreSQL gives them). */
    private static final Map<String, String> UNIQUE_FIELDS = Map.of(
            "products_sku_key", "sku",
            "product_batches_batch_code_key", "batchCode",
            "users_email_key", "email",
            "machines_code_key", "code",
            "machine_slots_machine_id_slot_code_key", "slotCode");

    private final ErrorResponses responses;

    @ExceptionHandler(org.springframework.security.core.AuthenticationException.class)
    public ResponseEntity<Object> handleAuthentication(WebRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header("Cache-Control", "no-store")
                .header("WWW-Authenticate", "Bearer")
                .body(responses.build(401, "Unauthorized", ErrorCode.INVALID_CREDENTIALS, "Invalid email or password", path(request)));
    }

    /** Issue #147: every exception of ours (400, 401, 403, 404, 409, 410, 429). */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleApi(ApiException ex, WebRequest request) {
        HttpStatus status = ex.status();
        ApiErrorResponse body = responses.build(status.value(), reason(status, ex), ex.explicitCode(), ex.getMessage(), ex.params(),
                ex.fieldErrors(), path(request));
        HttpHeaders headers = new HttpHeaders();
        if (body.status() == status.value()) headers.addAll(ex.headers());
        return new ResponseEntity<>(body, headers, HttpStatusCode.valueOf(body.status()));
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<Object> handleAccessDenied(WebRequest request) {
        return error(HttpStatus.FORBIDDEN, "Forbidden", ErrorCode.FORBIDDEN, "Access denied", List.of(), request);
    }

    @ExceptionHandler(com.fruitmachine.backend.payment.gateway.PaymentProviderException.class)
    public ResponseEntity<Object> handleProvider(WebRequest request) {
        // Provider details stay in the server log; clients only learn that the provider is unavailable.
        return error(HttpStatus.BAD_GATEWAY, "Bad Gateway", ErrorCode.PAYMENT_PROVIDER_ERROR, "Payment provider is currently unavailable", List.of(), request);
    }

    @ExceptionHandler(com.fruitmachine.backend.media.storage.MediaStorageUnavailableException.class)
    public ResponseEntity<Object> handleMediaStorage(WebRequest request) {
        // Issue #80: storage details stay in the server log (container and blob name only); the request was rolled back.
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "30")
                .body(responses.build(503, "Service Unavailable", ErrorCode.MEDIA_STORAGE_UNAVAILABLE,
                        com.fruitmachine.backend.media.storage.MediaStorageUnavailableException.CODE
                                + ": media storage is currently unavailable, try again later", path(request)));
    }

    /** Issue #147: a row changed by someone else meanwhile (JPA version check). */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Object> handleOptimisticLock(WebRequest request) {
        return error(HttpStatus.CONFLICT, "Conflict", ErrorCode.CONCURRENT_UPDATE, "The data was changed by someone else; reload and try again",
                List.of(), request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Object> handleDataConflict(DataIntegrityViolationException ex, WebRequest request) {
        // Never expose SQL, constraint names or rejected values to clients (issue #147: a unique rule says only which field).
        if (isUniqueViolation(ex)) {
            String field = UNIQUE_FIELDS.get(constraintName(ex));
            List<FieldErrorItem> fields = field == null ? List.of() : List.of(FieldErrorItem.of(field, ErrorCode.DUPLICATE, field + " is already in use"));
            return error(HttpStatus.CONFLICT, "Conflict", ErrorCode.DUPLICATE, "Request conflicts with existing data", fields, request);
        }
        return error(HttpStatus.CONFLICT, "Conflict", ErrorCode.CONFLICT, "Request conflicts with existing data", List.of(), request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
        Map<String, FieldErrorItem> errors = new LinkedHashMap<>();
        ex.getConstraintViolations().forEach(v -> {
            String field = v.getPropertyPath().toString();
            errors.putIfAbsent(field, item(field, v, v.getMessage()));
        });
        return validation(new ArrayList<>(errors.values()), request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        log.error("Unhandled request exception of type {}", ex.getClass().getName());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", ErrorCode.INTERNAL_ERROR, "An unexpected error occurred", List.of(), request);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, FieldErrorItem> errors = new LinkedHashMap<>();
        ex.getBindingResult().getAllErrors().forEach(e -> {
            String field = e instanceof FieldError fieldError ? fieldError.getField() : e.getObjectName();
            errors.putIfAbsent(field, item(field, e));
        });
        return validation(new ArrayList<>(errors.values()), request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (ex.isForReturnValue()) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", ErrorCode.INTERNAL_ERROR, "An unexpected error occurred",
                    List.of(), request);
        }
        Map<String, FieldErrorItem> errors = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(result -> {
            String name = result.getMethodParameter().getParameterName();
            String key = name == null ? "argument" + result.getMethodParameter().getParameterIndex() : name;
            result.getResolvableErrors().forEach(e -> {
                String field = e instanceof FieldError fieldError ? key + "." + fieldError.getField() : key;
                ConstraintViolation<?> violation = unwrap(result, e);
                String message = e.getDefaultMessage() == null ? "Invalid value" : e.getDefaultMessage();
                errors.putIfAbsent(field, violation != null ? item(field, violation, message)
                        : coded(field, ValidationCodes.of(code(e.getCodes()), Map.of(), null), message));
            });
        });
        return validation(new ArrayList<>(errors.values()), request);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        JsonMappingException mapping = cause(ex, JsonMappingException.class);
        if (mapping != null) {
            String field = path(mapping);
            if (mapping instanceof UnrecognizedPropertyException unknown) {
                return unknownField(unknown.getPropertyName(), request);
            }
            // The DTO names the field itself; Jackson's path is empty when the unknown property comes before a record's known ones.
            Throwable root = rootCause(mapping);
            if (root instanceof com.fruitmachine.backend.common.error.UnknownRequestFieldException unknown) {
                return unknownField(field.isEmpty() ? unknown.field() : field, request);
            }
            if (mapping instanceof InvalidFormatException invalid && !field.isEmpty()) {
                return validation(List.of(typeError(field, invalid.getTargetType(), "Invalid value")), request);
            }
            if (mapping instanceof MismatchedInputException mismatched && !field.isEmpty() && mismatched.getTargetType() != null) {
                return validation(List.of(typeError(field, mismatched.getTargetType(), "Invalid value")), request);
            }
        }
        return error(HttpStatus.BAD_REQUEST, "Bad Request", ErrorCode.MALFORMED_BODY, "Request body is missing or malformed", List.of(), request);
    }

    /** Issue #147: a path variable or query parameter of the wrong type (UUID, enum, number). */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String field = ex instanceof MethodArgumentTypeMismatchException m ? m.getName() : ex.getPropertyName();
        if (field == null) return super.handleTypeMismatch(ex, headers, status, request);
        return validation(List.of(typeError(field, ex.getRequiredType(), "Invalid value")), request);
    }

    @Override
    protected ResponseEntity<Object> handleMissingServletRequestParameter(
            MissingServletRequestParameterException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return validation(List.of(FieldErrorItem.of(ex.getParameterName(), ErrorCode.REQUIRED, ex.getParameterName() + " is required")), request);
    }

    @Override
    protected ResponseEntity<Object> handleMissingServletRequestPart(
            MissingServletRequestPartException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return validation(List.of(FieldErrorItem.of(ex.getRequestPartName(), ErrorCode.REQUIRED, ex.getRequestPartName() + " is required")), request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String reason = knownStatus == null ? "Request Failed" : knownStatus.getReasonPhrase();
        // Preserve framework headers (e.g. Allow on HTTP 405), replace unsafe details.
        return new ResponseEntity<>(responses.build(status.value(), reason, null, reason, path(request)), headers, status);
    }

    // ---- helpers ----

    private ResponseEntity<Object> unknownField(String field, WebRequest request) {
        return ResponseEntity.badRequest().body(responses.build(400, "Bad Request", ErrorCode.UNKNOWN_FIELD, "Unknown request field " + field,
                Map.of("field", field), List.of(FieldErrorItem.of(field, ErrorCode.UNKNOWN_FIELD, "Unknown request field")), path(request)));
    }

    private ResponseEntity<Object> validation(List<FieldErrorItem> fields, WebRequest request) {
        return error(HttpStatus.BAD_REQUEST, "Validation Failed", ErrorCode.VALIDATION_FAILED, "Request validation failed", fields, request);
    }

    private ResponseEntity<Object> error(HttpStatus status, String error, ErrorCode code, String message, List<FieldErrorItem> fields, WebRequest request) {
        return ResponseEntity.status(status).body(responses.build(status.value(), error, code, message, Map.of(), fields, path(request)));
    }

    private static FieldErrorItem typeError(String field, @Nullable Class<?> type, String message) {
        if (type != null && UUID.class.isAssignableFrom(type)) return FieldErrorItem.of(field, ErrorCode.INVALID_ID, message);
        if (type != null && type.isEnum()) {
            List<String> allowed = Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList();
            return FieldErrorItem.of(field, ErrorCode.INVALID_VALUE, Map.of("allowed", allowed), message);
        }
        return FieldErrorItem.of(field, ErrorCode.INVALID_VALUE, message);
    }

    private static FieldErrorItem item(String field, ObjectError error) {
        String message = error.getDefaultMessage() == null ? "Invalid value" : error.getDefaultMessage();
        if ("typeMismatch".equals(error.getCode()) && error instanceof FieldError fe) {
            return FieldErrorItem.of(field, fe.getRejectedValue() != null && looksLikeId(field) ? ErrorCode.INVALID_ID : ErrorCode.INVALID_VALUE, message);
        }
        try {
            @SuppressWarnings("unchecked")
            ConstraintViolation<Object> violation = error.unwrap(ConstraintViolation.class);
            return item(field, violation, message);
        } catch (IllegalArgumentException ex) {
            return coded(field, ValidationCodes.of(error.getCode(), Map.of(), null), message);
        }
    }

    private static FieldErrorItem item(String field, ConstraintViolation<?> violation, String message) {
        return coded(field, ValidationCodes.of(violation), message);
    }

    private static FieldErrorItem coded(String field, ValidationCodes.Coded coded, String message) {
        return FieldErrorItem.of(field, coded.code(), coded.params(), message);
    }

    @Nullable
    private static ConstraintViolation<?> unwrap(org.springframework.validation.method.ParameterValidationResult result,
            org.springframework.context.MessageSourceResolvable error) {
        try {
            return result.unwrap(error, ConstraintViolation.class);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** The constraint name among Spring's message codes (e.g. "Min.page" → no, the last plain one, "Min"). */
    @Nullable
    private static String code(@Nullable String[] codes) {
        if (codes == null || codes.length == 0) return null;
        return codes[codes.length - 1];
    }

    private static boolean looksLikeId(String field) {
        return field.equals("id") || field.endsWith("Id");
    }

    private static String path(JsonMappingException ex) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference reference : ex.getPath()) {
            if (reference.getFieldName() != null) {
                if (!path.isEmpty()) path.append('.');
                path.append(reference.getFieldName());
            } else if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            }
        }
        return path.toString();
    }

    @Nullable
    private static <T extends Throwable> T cause(Throwable ex, Class<T> type) {
        Set<Throwable> seen = new LinkedHashSet<>();
        for (Throwable t = ex; t != null && seen.add(t); t = t.getCause()) {
            if (type.isInstance(t)) return type.cast(t);
        }
        return null;
    }

    private static Throwable rootCause(Throwable ex) {
        Set<Throwable> seen = new LinkedHashSet<>();
        Throwable t = ex;
        while (t.getCause() != null && seen.add(t)) t = t.getCause();
        return t;
    }

    private static boolean isUniqueViolation(Throwable ex) {
        java.sql.SQLException sql = cause(ex, java.sql.SQLException.class);
        return sql != null && "23505".equals(sql.getSQLState());
    }

    @Nullable
    private static String constraintName(Throwable ex) {
        var hibernate = cause(ex, org.hibernate.exception.ConstraintViolationException.class);
        return hibernate == null ? null : hibernate.getConstraintName();
    }

    private static String reason(HttpStatus status, ApiException ex) {
        return status.getReasonPhrase();
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "";
    }
}
