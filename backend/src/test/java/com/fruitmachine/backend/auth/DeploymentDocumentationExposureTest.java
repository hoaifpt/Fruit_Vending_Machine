package com.fruitmachine.backend.auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * DF-08 (Report 5): the deployed backend never exposes its API description publicly. Checks the deployment files themselves: the
 * staging profile serves the documentation unless API_DOCS_ENABLED=false and production never does, Caddy (the only public entry point, HTTPS) answers 404 for the documentation
 * paths, and the backend's plain HTTP port is bound to the loopback interface only.
 */
class DeploymentDocumentationExposureTest {
    static final Path ROOT = Path.of("..");

    @Test
    @SuppressWarnings("unchecked")
    void theStagingProfileServesTheDocumentationUnlessTurnedOffAndProductionNever() throws IOException {
        Map<String, Object> staging = new Yaml().load(Files.readString(Path.of("src/main/resources/application-staging.yaml")));
        Map<String, Object> springdoc = (Map<String, Object>) staging.get("springdoc");
        for (String part : List.of("api-docs", "swagger-ui"))
            assertThat(((Map<String, Object>) springdoc.get(part)).get("enabled")).as(part).isEqualTo("${API_DOCS_ENABLED:true}");
        Map<String, Object> prod = new Yaml().load(Files.readString(Path.of("src/main/resources/application-prod.yaml")));
        Map<String, Object> prodDocs = (Map<String, Object>) prod.get("springdoc");
        for (String part : List.of("api-docs", "swagger-ui"))
            assertThat(((Map<String, Object>) prodDocs.get(part)).get("enabled")).as("prod " + part).isEqualTo(false);
    }

    @Test
    void theOnlyPublicEntryPointAnswers404ForTheDocumentation() throws IOException {
        String caddy = Files.readString(ROOT.resolve("infra/caddy/Caddyfile"));
        String matcher = caddy.lines().filter(line -> line.strip().startsWith("@apiDocs path ")).findFirst().orElseThrow();
        assertThat(matcher).contains("/swagger-ui*", "/swagger-ui.html", "/v3/api-docs", "/v3/api-docs/*", "/v3/api-docs.yaml");
        int respond = caddy.indexOf("respond @apiDocs 404"), proxy = caddy.indexOf("reverse_proxy app:8080");
        assertThat(respond).as("the 404 is declared").isPositive();
        assertThat(proxy).as("the backend is proxied").isPositive();
    }

    @Test
    void theBackendHttpPortIsBoundToTheLoopbackInterfaceOnly() throws IOException {
        String compose = Files.readString(ROOT.resolve("compose.yaml"));
        assertThat(compose).contains("\"127.0.0.1:8080:8080\"").doesNotContain("- \"8080:8080\"");
    }

    /** A rewritten Caddyfile must reach the running Caddy: the folder is mounted (not the file's old inode) and the deploy reloads it. */
    @Test
    void theDeploymentAppliesAChangedCaddyfile() throws IOException {
        String compose = Files.readString(ROOT.resolve("compose.yaml"));
        assertThat(compose).contains("- ./infra/caddy:/etc/caddy:ro").doesNotContain("./infra/caddy/Caddyfile:/etc/caddy/Caddyfile");
        String deploy = Files.readString(ROOT.resolve(".github/workflows/deploy-dev.yml"));
        int up = deploy.indexOf("docker compose up -d --build app caddy"),
                reload = deploy.indexOf("docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile");
        assertThat(up).as("the deploy starts Caddy").isPositive();
        assertThat(reload).as("the deploy reloads Caddy after starting it").isGreaterThan(up);
    }
}
