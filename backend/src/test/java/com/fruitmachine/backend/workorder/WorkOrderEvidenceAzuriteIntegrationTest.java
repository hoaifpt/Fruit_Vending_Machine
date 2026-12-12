package com.fruitmachine.backend.workorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.media.MediaFixtures;
import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.storage.AzureBlobMediaStorage;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Issue #82 against Azurite: a work order photo uploaded by the assignee lands in the private container, is readable only through the
 * signed URL the API returns (anonymous reads are refused), and the thumbnail likewise. Random account and key per run.
 */
class WorkOrderEvidenceAzuriteIntegrationTest extends AbstractOrderIntegrationTest {
    static final String ACCOUNT = "fvevidence";
    static final String KEY = randomKey();
    static final GenericContainer<?> AZURITE = new GenericContainer<>("mcr.microsoft.com/azure-storage/azurite:3.33.0")
            .withCommand("azurite-blob", "--blobHost", "0.0.0.0", "--loose")
            .withEnv("AZURITE_ACCOUNTS", ACCOUNT + ":" + KEY)
            .withExposedPorts(10000)
            .waitingFor(Wait.forListeningPort());
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static {
        AZURITE.start();
        AzureBlobMediaStorage.create(new MediaProperties(connectionString(), null, "catalog", "private", Duration.ofMinutes(5), Duration.ofSeconds(10), 2,
                Duration.ofDays(7), false)).ensureContainers();
    }

    static String randomKey() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    static String connectionString() {
        return "DefaultEndpointsProtocol=http;AccountName=" + ACCOUNT + ";AccountKey=" + KEY + ";BlobEndpoint=http://" + AZURITE.getHost() + ":"
                + AZURITE.getMappedPort(10000) + "/" + ACCOUNT + ";";
    }

    @DynamicPropertySource
    static void azurite(DynamicPropertyRegistry registry) {
        registry.add("app.media.connection-string", WorkOrderEvidenceAzuriteIntegrationTest::connectionString);
    }

    static HttpResponse<byte[]> get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void anAssigneePhotoIsPrivateAndReadableOnlyThroughItsSignedUrl() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "INCIDENT", "machineId", machine, "title", "Azurite evidence",
                "assigneeId", staff.id()), admin.token(), 201);
        String base = "/api/v1/work-orders/" + order.path("id").asText();
        fixtures.startWork(order.path("id").asText(), staff.token());

        MvcResult result = mvc.perform(multipart(base + "/attachments").file(new MockMultipartFile("file", "machine.png", "image/png",
                MediaFixtures.image("png", 900, 600))).param("phase", "AT_MACHINE").header("Authorization", "Bearer " + staff.token())).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode attachment = json.readTree(result.getResponse().getContentAsString()).path("data");
        String url = attachment.path("url").asText();
        assertThat(java.net.URLDecoder.decode(url, java.nio.charset.StandardCharsets.UTF_8))
                .contains("/" + ACCOUNT + "/private/work-orders/" + order.path("id").asText() + "/").contains("sig=").contains("sp=r");

        var signed = get(url);
        assertThat(signed.statusCode()).isEqualTo(200);
        assertThat(signed.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(signed.headers().firstValue("Cache-Control")).hasValue("private, no-store");
        assertThat(ImageIO.read(new ByteArrayInputStream(signed.body())).getWidth()).isEqualTo(900);
        assertThat(get(attachment.path("thumbnailUrl").asText()).statusCode()).isEqualTo(200);
        // Without the signature the private container refuses the read.
        assertThat(get(url.substring(0, url.indexOf('?'))).statusCode()).isIn(401, 403, 404);

        // Listing again gives working links too.
        var listed = fixtures.api("GET", base + "/attachments", null, staff.token(), 200).path("content");
        assertThat(listed).as("the check-in photo and this one").hasSize(2);
        for (JsonNode photo : listed) assertThat(get(photo.path("url").asText()).statusCode()).isEqualTo(200);
    }
}
