package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// This slice tests MVC response handling only; authentication is covered by full-chain tests.
@WebMvcTest(value = GlobalExceptionHandlerTest.TestController.class,
        excludeAutoConfiguration = org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration.class)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc(addFilters = false)
@Import({GlobalExceptionHandler.class, com.fruitmachine.backend.common.error.ErrorResponses.class, GlobalExceptionHandlerTest.TestController.class})
class GlobalExceptionHandlerTest {
    @Autowired MockMvc mvc;

    @Test
    void serializesCommonSuccessResponse() throws Exception {
        mvc.perform(post("/foundation-test/body").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"name\":\"Test\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.message").value("Request completed successfully"))
                .andExpect(jsonPath("$.data.name").value("Test"));
    }

    @Test
    void mapsNotFoundBadRequestAndConflict() throws Exception {
        Map<String, String> codes = Map.of("not-found", "NOT_FOUND", "bad-request", "BAD_REQUEST", "conflict", "CONFLICT");
        for (var expected : Map.of("not-found", 404, "bad-request", 400, "conflict", 409).entrySet()) {
            String path = "/foundation-test/error/" + expected.getKey();
            mvc.perform(get(path)).andExpect(status().is(expected.getValue()))
                    .andExpect(jsonPath("$.status").value(expected.getValue()))
                    .andExpect(jsonPath("$.timestamp").isString())
                    .andExpect(jsonPath("$.message").value("Public error message"))
                    .andExpect(jsonPath("$.path").value(path))
                    // Issue #147: the default code of the status; no params, no field errors.
                    .andExpect(jsonPath("$.code").value(codes.get(expected.getKey())))
                    .andExpect(jsonPath("$.params").doesNotExist())
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }
    }

    @Test
    void returnsFieldErrorsWithoutRejectedValues() throws Exception {
        mvc.perform(post("/foundation-test/body").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invalid-secret\",\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.message").value("Request validation failed"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='email')].message").value("Email must be valid"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='email')].code").value("EMAIL"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='name')].message").value("Name must not be blank"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='name')].code").value("REQUIRED"))
                .andExpect(content().string(not(containsString("invalid-secret"))));
    }

    @Test
    void handlesMethodParameterValidation() throws Exception {
        mvc.perform(get("/foundation-test/number").param("count", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("count"))
                .andExpect(jsonPath("$.fieldErrors[0].code").value("MIN"))
                .andExpect(jsonPath("$.fieldErrors[0].params.min").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Count must be positive"));
    }

    @Test
    void handlesMalformedJsonMissingParametersAndTypeMismatch() throws Exception {
        mvc.perform(post("/foundation-test/body").contentType(MediaType.APPLICATION_JSON).content("{bad-secret"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Request body is missing or malformed"))
                .andExpect(jsonPath("$.code").value("MALFORMED_BODY"))
                .andExpect(content().string(not(containsString("bad-secret"))));
        mvc.perform(post("/foundation-test/body").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_BODY"));
        // Issue #147: a missing query parameter, a wrong number, a wrong UUID in the path.
        mvc.perform(get("/foundation-test/number"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("count")).andExpect(jsonPath("$.fieldErrors[0].code").value("REQUIRED"));
        mvc.perform(get("/foundation-test/number").param("count", "not-a-number"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("count")).andExpect(jsonPath("$.fieldErrors[0].code").value("INVALID_VALUE"))
                .andExpect(content().string(not(containsString("not-a-number"))));
        mvc.perform(get("/foundation-test/things/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("id")).andExpect(jsonPath("$.fieldErrors[0].code").value("INVALID_ID"));
    }

    @Test
    void hidesInternalAndDatabaseExceptionDetails() throws Exception {
        mvc.perform(get("/foundation-test/error/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andExpect(content().string(not(containsString("db_password"))));
        mvc.perform(get("/foundation-test/error/data-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Request conflicts with existing data"))
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(content().string(not(containsString("db_password"))));
    }

    @Test
    void handlesMissingRouteAndPreservesMethodNotAllowedHeader() throws Exception {
        mvc.perform(get("/foundation-test/missing"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.path").value("/foundation-test/missing"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get("/foundation-test/body"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    // ---- issue #147: codes, params and coded field errors ----

    @Test
    void takesTheCodeFromTheMessagePrefixAndKeepsThePrefixInTheMessage() throws Exception {
        mvc.perform(get("/foundation-test/error/prefixed"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("JAM_LOWER_GATE_ONLY"))
                .andExpect(jsonPath("$.message").value("JAM_LOWER_GATE_ONLY: column A only has a jammed-bowl task"));
        // An explicit code wins; params carry the values of the sentence.
        mvc.perform(get("/foundation-test/error/explicit"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SLOT_CAPACITY_EXCEEDED"))
                .andExpect(jsonPath("$.params.capacity").value(8))
                .andExpect(jsonPath("$.params.physical").value(5))
                .andExpect(jsonPath("$.params.requested").value(4));
        // The details of a conflict (issue #78) are params now.
        mvc.perform(get("/foundation-test/error/details"))
                .andExpect(jsonPath("$.code").value("KIOSK_ORDER_IN_PROGRESS"))
                .andExpect(jsonPath("$.params.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.fieldErrors").doesNotExist());
    }

    @Test
    void anUndocumentedPrefixFailsLoudlyUnderStrictCodes() throws Exception {
        // Surefire sets app.errors.strict-codes=true: a code missing from ErrorCode turns into a 500 so the test that reaches it fails.
        mvc.perform(get("/foundation-test/error/undocumented"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("Undocumented error code NOT_A_DOCUMENTED_CODE"));
    }

    @Test
    void codesEveryOtherExceptionOfOurs() throws Exception {
        mvc.perform(get("/foundation-test/error/gone")).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("GONE"));
        mvc.perform(get("/foundation-test/error/forbidden")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_ASSIGNEE"));
        mvc.perform(get("/foundation-test/error/access-denied")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/foundation-test/error/unauthorized")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN")).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/foundation-test/error/bad-credentials")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mvc.perform(get("/foundation-test/error/too-many")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS")).andExpect(jsonPath("$.params.retryAfterSeconds").value(30))
                .andExpect(header().string("Retry-After", "30"));
        mvc.perform(get("/foundation-test/error/provider")).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("PAYMENT_PROVIDER_ERROR"));
        mvc.perform(get("/foundation-test/error/storage")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MEDIA_STORAGE_UNAVAILABLE"));
        mvc.perform(get("/foundation-test/error/stale")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"));
        // An old BadRequestException with field messages: VALIDATION_FAILED, each field INVALID_VALUE, or the prefix code for both.
        mvc.perform(get("/foundation-test/error/old-fields"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("note")).andExpect(jsonPath("$.fieldErrors[0].code").value("INVALID_VALUE"));
        mvc.perform(get("/foundation-test/error/prefixed-fields"))
                .andExpect(jsonPath("$.code").value("EXCEEDS_FREE_SPACE")).andExpect(jsonPath("$.fieldErrors[0].code").value("EXCEEDS_FREE_SPACE"));
    }

    @Test
    void codesBeanValidationAndUnreadableBodies() throws Exception {
        // @Size(max) → TOO_LONG with max; @Size(min) → TOO_SHORT with min; @Digits → DECIMAL_PLACES; @Positive; @Pattern.
        mvc.perform(post("/foundation-test/rules").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + "x".repeat(11) + "\",\"code\":\"a\",\"price\":1.234,\"count\":-1,\"slot\":\"Z\",\"tags\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='title')].code").value("TOO_LONG"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='title')].params.max").value(10))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='code')].code").value("TOO_SHORT"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='code')].params.min").value(2))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='price')].code").value("DECIMAL_PLACES"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='price')].params.fraction").value(2))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='count')].code").value("POSITIVE"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='slot')].code").value("PATTERN"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='tags')].code").value("REQUIRED"))
                .andExpect(content().string(not(containsString("xxxxxxxxxxx"))));
        // Unknown property (the any-setter of our DTOs): UNKNOWN_FIELD, top-level too.
        mvc.perform(post("/foundation-test/rules").contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"ok\",\"surprise\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELD")).andExpect(jsonPath("$.params.field").value("surprise"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("surprise")).andExpect(jsonPath("$.fieldErrors[0].code").value("UNKNOWN_FIELD"));
        // Issue #147 fix: a record DTO buffers its properties, so the unknown one may fail before or after the known ones (JSON order).
        for (String body : java.util.List.of("{\"surprise\":1,\"token\":\"t\"}", "{\"token\":\"t\",\"surprise\":1}", "{\"surprise\":1}")) {
            mvc.perform(post("/foundation-test/record").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("UNKNOWN_FIELD")).andExpect(jsonPath("$.params.field").value("surprise"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("surprise"));
        }
        // A bad UUID or enum in the body: the field, INVALID_ID / INVALID_VALUE with the allowed values.
        mvc.perform(post("/foundation-test/rules").contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"nope\"}"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("owner")).andExpect(jsonPath("$.fieldErrors[0].code").value("INVALID_ID"));
        mvc.perform(post("/foundation-test/rules").contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"HUGE\"}"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("level")).andExpect(jsonPath("$.fieldErrors[0].code").value("INVALID_VALUE"))
                .andExpect(jsonPath("$.fieldErrors[0].params.allowed[0]").value("LOW"))
                .andExpect(jsonPath("$.fieldErrors[0].params.allowed[1]").value("HIGH"));
    }

    // Test-only controller; no feature API is added to production.
    @RestController
    public static class TestController {
        @GetMapping("/foundation-test/error/{kind}")
        public void error(@PathVariable String kind) {
            switch (kind) {
                case "not-found" -> throw new ResourceNotFoundException("Public error message");
                case "bad-request" -> throw new BadRequestException("Public error message");
                case "conflict" -> throw new ConflictException("Public error message");
                case "data-conflict" -> throw new DataIntegrityViolationException("db_password=internal-secret");
                case "prefixed" -> throw new ConflictException("JAM_LOWER_GATE_ONLY: column A only has a jammed-bowl task");
                case "explicit" -> throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.SLOT_CAPACITY_EXCEEDED,
                        Map.of("capacity", 8, "physical", 5, "requested", 4), "SLOT_CAPACITY_EXCEEDED: Slot capacity exceeded");
                case "details" -> throw new ConflictException("KIOSK_ORDER_IN_PROGRESS: resume it", Map.of("status", "PENDING_PAYMENT"));
                case "undocumented" -> throw new ConflictException("NOT_A_DOCUMENTED_CODE: whatever");
                case "gone" -> throw new GoneException("Link expired");
                case "forbidden" -> throw new ForbiddenException("NOT_ASSIGNEE: only the assignee");
                case "access-denied" -> throw new org.springframework.security.access.AccessDeniedException("x");
                case "unauthorized" -> throw new UnauthorizedException("INVALID_REFRESH_TOKEN: unknown");
                case "bad-credentials" -> throw new org.springframework.security.authentication.BadCredentialsException("x");
                case "too-many" -> throw new com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException(java.time.Duration.ofSeconds(30));
                case "provider" -> throw new com.fruitmachine.backend.payment.gateway.PaymentProviderException("secret provider body");
                case "storage" -> throw new com.fruitmachine.backend.media.storage.MediaStorageUnavailableException("container x");
                case "stale" -> throw new org.springframework.orm.ObjectOptimisticLockingFailureException(Object.class, "id");
                case "old-fields" -> throw new BadRequestException("Request validation failed", Map.of("note", "note is required"));
                case "prefixed-fields" -> throw new BadRequestException("EXCEEDS_FREE_SPACE: too many", Map.of("plannedQuantity", "too many"));
                default -> throw new IllegalStateException("db_password=internal-secret");
            }
        }

        @PostMapping("/foundation-test/body")
        public ApiResponse<Map<String, String>> body(@Valid @RequestBody TestRequest body) {
            return ApiResponse.success("Request completed successfully", Map.of("name", body.name()));
        }

        @GetMapping("/foundation-test/things/{id}")
        public ApiResponse<String> thing(@PathVariable java.util.UUID id) {
            return ApiResponse.success("ok", id.toString());
        }

        @PostMapping("/foundation-test/record")
        public ApiResponse<String> record(@Valid @RequestBody RecordRequest body) {
            return ApiResponse.success("ok", "ok");
        }

        @PostMapping("/foundation-test/rules")
        public ApiResponse<String> rules(@Valid @RequestBody RulesRequest body) {
            return ApiResponse.success("ok", "ok");
        }

        @GetMapping("/foundation-test/number")
        public ApiResponse<Integer> number(@RequestParam @Min(value = 1, message = "Count must be positive") int count) {
            return ApiResponse.success("Request completed successfully", count);
        }
    }

    public enum Level { LOW, HIGH }

    /** Issue #147: a record with the any-setter every request DTO of the project has. */
    public record RecordRequest(String token) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
        }
    }

    /** Issue #147: one field per validation rule. */
    public static final class RulesRequest {
        @jakarta.validation.constraints.Size(max = 10) public String title;
        @jakarta.validation.constraints.Size(min = 2, max = 64) public String code;
        @jakarta.validation.constraints.Digits(integer = 6, fraction = 2) public java.math.BigDecimal price;
        @jakarta.validation.constraints.Positive public Integer count;
        @jakarta.validation.constraints.Pattern(regexp = "[AB]") public String slot;
        @jakarta.validation.constraints.NotEmpty public java.util.List<String> tags = java.util.List.of("x");
        public java.util.UUID owner;
        public Level level;

        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
        }
    }

    public record TestRequest(
            @NotBlank(message = "Email must not be blank") @Email(message = "Email must be valid") String email,
            @NotBlank(message = "Name must not be blank") String name) {}
}
