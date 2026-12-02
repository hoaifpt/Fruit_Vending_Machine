package com.fruitmachine.backend.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.azure.storage.blob.BlobServiceClientBuilder;
import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.media.storage.AzureBlobMediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorageUnavailableException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Issue #80 against Azurite (Azure Storage emulator): headers, anonymous catalog reads, private blobs only through signed URLs that expire,
 * immutable names, outage as {@link MediaStorageUnavailableException}, and no secret in the logs. The account and its key are random
 * per run (AZURITE_ACCOUNTS), so no key is committed.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AzuriteMediaStorageTest {
    static final String ACCOUNT = "fvmediatest";
    static final String KEY = randomKey();

    @Container
    static final GenericContainer<?> AZURITE = new GenericContainer<>("mcr.microsoft.com/azure-storage/azurite:3.33.0")
            .withCommand("azurite-blob", "--blobHost", "0.0.0.0", "--loose")
            .withEnv("AZURITE_ACCOUNTS", ACCOUNT + ":" + KEY)
            .withExposedPorts(10000)
            .waitingFor(Wait.forListeningPort());

    static AzureBlobMediaStorage storage;
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static String randomKey() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    static String connectionString() {
        return "DefaultEndpointsProtocol=http;AccountName=" + ACCOUNT + ";AccountKey=" + KEY + ";BlobEndpoint=http://" + AZURITE.getHost() + ":"
                + AZURITE.getMappedPort(10000) + "/" + ACCOUNT + ";";
    }

    static MediaProperties properties(String connectionString, Duration timeout, int maxTries) {
        return new MediaProperties(connectionString, null, "catalog", "private", Duration.ofMinutes(5), timeout, maxTries, Duration.ofDays(7), false);
    }

    @BeforeAll
    static void createContainers() {
        storage = AzureBlobMediaStorage.create(properties(connectionString(), Duration.ofSeconds(10), 2));
        storage.ensureContainers();
        storage.ensureContainers();
    }

    @Test
    void catalogBlobsKeepTheirHeadersAndAreReadableAnonymously(CapturedOutput output) throws Exception {
        String name = "products/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".png";
        byte[] png = MediaFixtures.image("png", 10, 10);
        storage.put("catalog", name, png, "image/png", MediaService.CATALOG_CACHE_CONTROL);

        var properties = new BlobServiceClientBuilder().connectionString(connectionString()).buildClient()
                .getBlobContainerClient("catalog").getBlobClient(name).getProperties();
        assertThat(properties.getContentType()).isEqualTo("image/png");
        assertThat(properties.getCacheControl()).isEqualTo("public, max-age=31536000, immutable");

        URI url = storage.publicUrl(name);
        assertThat(url.toString()).isEqualTo("http://" + AZURITE.getHost() + ":" + AZURITE.getMappedPort(10000) + "/" + ACCOUNT + "/catalog/" + name);
        HttpResponse<byte[]> response = get(url);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(png);
        assertThat(response.headers().firstValue("Cache-Control")).contains("public, max-age=31536000, immutable");

        // Names are immutable: a second upload under the same name is refused, the first blob stays.
        assertThatThrownBy(() -> storage.put("catalog", name, new byte[] {1}, "image/png", MediaService.CATALOG_CACHE_CONTROL))
                .isInstanceOf(MediaStorageUnavailableException.class);
        assertThat(get(url).body()).isEqualTo(png);
        assertThat(storage.list("catalog")).contains(name);

        storage.delete("catalog", name);
        storage.delete("catalog", name);
        assertThat(get(url).statusCode()).isEqualTo(404);
        assertThat(output.getAll()).doesNotContain(KEY, "AccountKey", "sig=");
    }

    @Test
    void privateBlobsNeedASignedUrlThatExpires(CapturedOutput output) throws Exception {
        String name = "customer-reports/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".jpg";
        byte[] jpeg = MediaFixtures.image("jpg", 10, 10);
        storage.put("private", name, jpeg, "image/jpeg", MediaService.PRIVATE_CACHE_CONTROL);

        URI anonymous = URI.create("http://" + AZURITE.getHost() + ":" + AZURITE.getMappedPort(10000) + "/" + ACCOUNT + "/private/" + name);
        assertThat(get(anonymous).statusCode()).isIn(401, 403, 404);

        URI signed = storage.signedReadUrl(name, Duration.ofMinutes(5));
        assertThat(signed.getQuery()).contains("sig=", "sp=r");
        HttpResponse<byte[]> response = get(signed);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(jpeg);
        assertThat(response.headers().firstValue("Cache-Control")).contains("private, no-store");

        // Read only: the same signature cannot write.
        var write = HTTP.send(HttpRequest.newBuilder(signed).header("x-ms-blob-type", "BlockBlob").PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[] {1}))
                .build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(write.statusCode()).isEqualTo(403);

        URI shortLived = storage.signedReadUrl(name, Duration.ofSeconds(1));
        Thread.sleep(2500);
        assertThat(get(shortLived).statusCode()).isEqualTo(403);
        assertThat(output.getAll()).doesNotContain(KEY, "AccountKey", "sig=");
    }

    @Test
    void anUnreachableStorageIsReportedWithoutSecrets(CapturedOutput output) {
        String unreachable = "DefaultEndpointsProtocol=http;AccountName=" + ACCOUNT + ";AccountKey=" + KEY + ";BlobEndpoint=http://127.0.0.1:1/" + ACCOUNT + ";";
        var down = AzureBlobMediaStorage.create(properties(unreachable, Duration.ofSeconds(2), 1));
        assertThatThrownBy(() -> down.put("catalog", "products/x/y.png", new byte[] {1}, "image/png", MediaService.CATALOG_CACHE_CONTROL))
                .isInstanceOf(MediaStorageUnavailableException.class).hasMessage("Media storage upload failed");
        assertThatThrownBy(() -> down.list("private")).isInstanceOf(MediaStorageUnavailableException.class);
        assertThat(output.getAll()).contains("Media storage upload of catalog/products/x/y.png failed").doesNotContain(KEY, "AccountKey");
    }

    @Test
    void anInvalidConnectionStringIsRejectedWithoutEchoingIt() {
        assertThatThrownBy(() -> AzureBlobMediaStorage.create(properties("AccountKey=" + KEY + ";garbage", Duration.ofSeconds(2), 1)))
                .isInstanceOf(IllegalStateException.class).hasNoCause()
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(KEY));
    }

    private static HttpResponse<byte[]> get(URI url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
