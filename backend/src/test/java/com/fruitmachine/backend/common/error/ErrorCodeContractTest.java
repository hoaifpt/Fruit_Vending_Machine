package com.fruitmachine.backend.common.error;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #147: the codes are a contract. Every code the sources put in front of an exception message is in ErrorCode; every ErrorCode is in
 * api.yaml with its description; every error response of the contract is an ApiErrorResponse. (At run time, app.errors.strict-codes turns an
 * undocumented prefix into a 500 in every test.)
 */
class ErrorCodeContractTest {
    private static final Path SOURCES = Path.of("src/main/java");
    private static final Pattern CONSTANT = Pattern.compile("(\\w+)\\s*=\\s*\"([A-Z][A-Z0-9_]{2,})\"");
    /** "CODE: …" given to an exception directly. */
    private static final Pattern LITERAL = Pattern.compile("(?:Exception|conflict|missing)\\(\\s*\"([A-Z][A-Z0-9_]{2,}): ");
    /** A constant put in front of a message: NAME + ": ", or the code argument of a conflict / missing helper. */
    private static final Pattern PREFIXED = Pattern.compile("\\b(?:(\\w+)\\.)?([A-Z][A-Z0-9_]{2,})\\s*\\+\\s*\": ");
    private static final Pattern HELPER = Pattern.compile("\\b(?:conflict|missing)\\(\\s*(?:\\w+\\.)?([A-Z][A-Z0-9_]{2,})\\s*,");
    private static final Pattern HELPER_LITERAL = Pattern.compile("\\b(?:conflict|missing)\\(\\s*\"([A-Z][A-Z0-9_]{2,})\"\\s*,");

    @Test
    void everyCodeTheSourcesUseIsInErrorCode() throws IOException {
        Map<String, String> sources = new HashMap<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) sources.put(file.toString(), Files.readString(file));
        }
        Map<String, Set<String>> constants = new HashMap<>();
        sources.values().forEach(s -> {
            Matcher m = CONSTANT.matcher(s);
            while (m.find()) constants.computeIfAbsent(m.group(1), k -> new TreeSet<>()).add(m.group(2));
        });
        Set<String> used = new TreeSet<>();
        sources.forEach((file, s) -> {
            if (file.endsWith("ErrorCode.java")) return;
            Matcher m = LITERAL.matcher(s);
            while (m.find()) used.add(m.group(1));
            m = HELPER_LITERAL.matcher(s);
            while (m.find()) used.add(m.group(1));
            for (Pattern p : List.of(PREFIXED, HELPER)) {
                m = p.matcher(s);
                while (m.find()) {
                    String name = p == PREFIXED ? m.group(2) : m.group(1);
                    used.addAll(constants.getOrDefault(name, Set.of()));
                }
            }
        });
        Set<String> documented = Arrays.stream(ErrorCode.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(used).as("the scan finds the codes in use").contains("GATES_OPEN", "SLOT_HAS_RESERVED_ITEM", "CHECK_IN_PHOTO_REQUIRED", "BATCH_NOT_BLOCKED");
        assertThat(used.stream().filter(c -> !documented.contains(c)).toList()).as("codes missing from ErrorCode").isEmpty();
    }

    @Test
    void everyErrorCodeIsInTheContractWithItsDescription() throws IOException {
        JsonNode contract = new ObjectMapper(new YAMLFactory()).readTree(Path.of("../api-contract/api.yaml").toFile());
        JsonNode schema = contract.at("/components/schemas/ErrorCode");
        List<String> listed = new ArrayList<>();
        schema.path("enum").forEach(v -> listed.add(v.asText()));
        assertThat(listed).containsExactlyElementsOf(Arrays.stream(ErrorCode.values()).map(Enum::name).toList());
        List<String> descriptions = new ArrayList<>();
        schema.path("x-enum-descriptions").forEach(v -> descriptions.add(v.asText()));
        assertThat(descriptions).containsExactlyElementsOf(Arrays.stream(ErrorCode.values()).map(ErrorCode::description).toList());
        assertThat(descriptions).allSatisfy(d -> assertThat(d).isNotBlank());

        JsonNode response = contract.at("/components/schemas/ApiErrorResponse");
        assertThat(response.path("required").toString()).contains("\"code\"");
        assertThat(response.at("/properties/code/$ref").asText()).isEqualTo("#/components/schemas/ErrorCode");
        assertThat(response.at("/properties/fieldErrors/type").toString()).contains("array");
        assertThat(response.at("/properties/params/type").toString()).contains("object");
        assertThat(response.at("/properties/fieldErrors/items/$ref").asText()).isEqualTo("#/components/schemas/FieldErrorItem");
        assertThat(contract.at("/components/schemas/FieldErrorItem/properties/code/$ref").asText()).isEqualTo("#/components/schemas/ErrorCode");
    }

    @Test
    void everyJsonErrorResponseOfTheContractIsAnApiErrorResponse() throws IOException {
        JsonNode contract = new ObjectMapper(new YAMLFactory()).readTree(Path.of("../api-contract/api.yaml").toFile());
        List<String> others = new ArrayList<>();
        contract.path("paths").fields().forEachRemaining(path -> path.getValue().fields().forEachRemaining(operation ->
                operation.getValue().path("responses").fields().forEachRemaining(response -> {
                    if (!response.getKey().matches("[45]\\d\\d")) return;
                    JsonNode json = response.getValue().at("/content/application~1json/schema");
                    if (json.isMissingNode()) return;
                    if (!"#/components/schemas/ApiErrorResponse".equals(json.path("$ref").asText()))
                        others.add(operation.getKey().toUpperCase() + " " + path.getKey() + " " + response.getKey());
                })));
        assertThat(others).isEmpty();
    }

    @Test
    void theExamplesOfTheContractCarryACode() throws IOException {
        JsonNode contract = new ObjectMapper(new YAMLFactory()).readTree(Path.of("../api-contract/api.yaml").toFile());
        Set<String> documented = Arrays.stream(ErrorCode.values()).map(Enum::name).collect(Collectors.toSet());
        List<String> wrong = new ArrayList<>();
        contract.path("paths").fields().forEachRemaining(path -> path.getValue().fields().forEachRemaining(operation ->
                operation.getValue().path("responses").fields().forEachRemaining(response -> {
                    if (!response.getKey().matches("[45]\\d\\d")) return;
                    JsonNode example = response.getValue().at("/content/application~1json/example");
                    if (example.isMissingNode() || !example.has("status")) return;
                    String where = operation.getKey().toUpperCase() + " " + path.getKey() + " " + response.getKey();
                    if (!documented.contains(example.path("code").asText())) wrong.add(where + " code " + example.path("code"));
                    if (example.has("fieldErrors") && !example.path("fieldErrors").isArray()) wrong.add(where + " fieldErrors");
                })));
        assertThat(wrong).isEmpty();
    }
}
