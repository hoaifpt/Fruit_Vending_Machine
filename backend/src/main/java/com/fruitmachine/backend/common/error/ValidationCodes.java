package com.fruitmachine.backend.common.error;

import jakarta.validation.ConstraintViolation;
import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Issue #147: the field code and params of a Bean Validation failure. */
public final class ValidationCodes {
    private ValidationCodes() {
    }

    public record Coded(ErrorCode code, Map<String, Object> params) {
    }

    public static Coded of(ConstraintViolation<?> violation) {
        Annotation annotation = violation.getConstraintDescriptor().getAnnotation();
        Map<String, Object> attributes = violation.getConstraintDescriptor().getAttributes();
        return of(annotation.annotationType().getSimpleName(), attributes, violation.getInvalidValue());
    }

    /** By the constraint's simple name (NotBlank, Size, …) and its attributes; unknown constraints → INVALID_VALUE. */
    public static Coded of(String constraint, Map<String, Object> attributes, Object value) {
        Map<String, Object> a = attributes == null ? Map.of() : attributes;
        return switch (constraint == null ? "" : constraint) {
            case "NotNull", "NotBlank", "NotEmpty" -> new Coded(ErrorCode.REQUIRED, Map.of());
            case "Size", "Length" -> {
                Object max = a.get("max");
                Object min = a.get("min");
                Integer size = size(value);
                if (size != null && max instanceof Integer m && size > m) yield new Coded(ErrorCode.TOO_LONG, Map.of("max", m));
                if (size != null && min instanceof Integer m && size < m) yield new Coded(ErrorCode.TOO_SHORT, Map.of("min", m));
                // Unknown size: say the bound that is set.
                yield min instanceof Integer m && m > 0 && !(max instanceof Integer x && x < Integer.MAX_VALUE)
                        ? new Coded(ErrorCode.TOO_SHORT, Map.of("min", m))
                        : new Coded(ErrorCode.TOO_LONG, max == null ? Map.of() : Map.of("max", max));
            }
            case "Min", "DecimalMin" -> new Coded(ErrorCode.MIN, bound("min", a.get("value")));
            case "Max", "DecimalMax" -> new Coded(ErrorCode.MAX, bound("max", a.get("value")));
            case "Positive", "PositiveOrZero" -> new Coded(ErrorCode.POSITIVE, Map.of());
            case "Email" -> new Coded(ErrorCode.EMAIL, Map.of());
            case "Pattern" -> new Coded(ErrorCode.PATTERN, Map.of());
            case "Digits" -> {
                Map<String, Object> p = new LinkedHashMap<>();
                if (a.get("integer") != null) p.put("integer", a.get("integer"));
                if (a.get("fraction") != null) p.put("fraction", a.get("fraction"));
                yield new Coded(ErrorCode.DECIMAL_PLACES, p);
            }
            default -> new Coded(ErrorCode.INVALID_VALUE, Map.of());
        };
    }

    private static Map<String, Object> bound(String name, Object value) {
        if (value == null) return Map.of();
        // DecimalMin / DecimalMax keep the bound as a string ("0.01"); a number reads better.
        if (value instanceof String s) {
            try {
                return Map.of(name, new java.math.BigDecimal(s));
            } catch (NumberFormatException ex) {
                return Map.of(name, s);
            }
        }
        return Map.of(name, value);
    }

    private static Integer size(Object value) {
        if (value instanceof CharSequence s) return s.length();
        if (value instanceof Collection<?> c) return c.size();
        if (value instanceof Map<?, ?> m) return m.size();
        if (value != null && value.getClass().isArray()) return Array.getLength(value);
        return null;
    }
}
