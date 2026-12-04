package com.fruitmachine.backend.media.storage;

import com.azure.core.util.BinaryData;
import com.azure.core.util.Context;
import com.azure.core.util.HttpClientOptions;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobRequestConditions;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.blob.models.PublicAccessType;
import com.azure.storage.blob.options.BlobContainerCreateOptions;
import com.azure.storage.blob.options.BlobParallelUploadOptions;
import com.azure.storage.blob.sas.BlobSasPermission;
import com.azure.storage.blob.sas.BlobServiceSasSignatureValues;
import com.azure.storage.common.policy.RequestRetryOptions;
import com.azure.storage.common.policy.RetryPolicyType;
import com.azure.storage.common.sas.SasProtocol;
import com.fruitmachine.backend.media.config.MediaProperties;
import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * Azure Blob Storage (or Azurite) through a connection string with an account key, which also signs the read-only SAS URLs. Every SDK
 * error is logged by class and HTTP status only (SDK messages may contain URLs) and rethrown as {@link MediaStorageUnavailableException}.
 */
@Slf4j
public class AzureBlobMediaStorage implements MediaStorage {
    private final BlobServiceClient service;
    private final String catalogContainer;
    private final String privateContainer;
    private final String publicBaseUrl;
    private final Duration timeout;

    AzureBlobMediaStorage(BlobServiceClient service, MediaProperties properties) {
        this.service = service;
        this.catalogContainer = properties.catalogContainer();
        this.privateContainer = properties.privateContainer();
        this.timeout = properties.timeout();
        String base = properties.publicBaseUrl() == null || properties.publicBaseUrl().isBlank()
                ? service.getBlobContainerClient(catalogContainer).getBlobContainerUrl() : properties.publicBaseUrl().strip();
        this.publicBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    public static AzureBlobMediaStorage create(MediaProperties properties) {
        Duration timeout = properties.timeout();
        BlobServiceClient client;
        try {
            client = new BlobServiceClientBuilder()
                    .connectionString(properties.connectionString().strip())
                    .retryOptions(new RequestRetryOptions(RetryPolicyType.EXPONENTIAL, properties.maxTries(), timeout, null, null, null))
                    .clientOptions(new HttpClientOptions().setConnectTimeout(timeout).setReadTimeout(timeout).setWriteTimeout(timeout)
                            .setResponseTimeout(timeout))
                    .buildClient();
        } catch (RuntimeException ex) {
            // The SDK message may echo the connection string: never chain or print it.
            throw new IllegalStateException("app.media.connection-string (AZURE_STORAGE_CONNECTION_STRING) is not a valid Azure Storage connection string");
        }
        return new AzureBlobMediaStorage(client, properties);
    }

    @Override
    public void put(String container, String blobName, byte[] bytes, String contentType, String cacheControl) {
        try {
            var options = new BlobParallelUploadOptions(BinaryData.fromBytes(bytes))
                    .setHeaders(new BlobHttpHeaders().setContentType(contentType).setCacheControl(cacheControl))
                    .setRequestConditions(new BlobRequestConditions().setIfNoneMatch("*"));
            service.getBlobContainerClient(container).getBlobClient(blobName).uploadWithResponse(options, timeout, Context.NONE);
        } catch (RuntimeException ex) {
            throw failure("upload", container, blobName, ex);
        }
    }

    @Override
    public void delete(String container, String blobName) {
        try {
            service.getBlobContainerClient(container).getBlobClient(blobName).deleteIfExistsWithResponse(null, null, timeout, Context.NONE);
        } catch (RuntimeException ex) {
            throw failure("delete", container, blobName, ex);
        }
    }

    @Override
    public URI publicUrl(String blobName) {
        return URI.create(publicBaseUrl + "/" + blobName);
    }

    @Override
    public URI signedReadUrl(String blobName, Duration ttl) {
        try {
            var blob = service.getBlobContainerClient(privateContainer).getBlobClient(blobName);
            var values = new BlobServiceSasSignatureValues(OffsetDateTime.now(ZoneOffset.UTC).plus(ttl), new BlobSasPermission().setReadPermission(true));
            if (blob.getBlobUrl().startsWith("https://")) values.setProtocol(SasProtocol.HTTPS_ONLY);
            return URI.create(blob.getBlobUrl() + "?" + blob.generateSas(values));
        } catch (RuntimeException ex) {
            throw failure("sign", privateContainer, blobName, ex);
        }
    }

    @Override
    public List<String> list(String container) {
        try {
            return service.getBlobContainerClient(container).listBlobs(null, timeout).stream().map(BlobItem::getName).toList();
        } catch (RuntimeException ex) {
            throw failure("list", container, "*", ex);
        }
    }

    @Override
    public void ensureContainers() {
        create(service.getBlobContainerClient(catalogContainer), PublicAccessType.BLOB);
        create(service.getBlobContainerClient(privateContainer), null);
    }

    private void create(BlobContainerClient container, PublicAccessType access) {
        try {
            if (container.createIfNotExistsWithResponse(new BlobContainerCreateOptions().setPublicAccessType(access), timeout, Context.NONE)
                    .getValue()) {
                log.info("Created media container {} (public access {})", container.getBlobContainerName(), access == null ? "none" : access);
            }
        } catch (RuntimeException ex) {
            throw failure("create container", container.getBlobContainerName(), "-", ex);
        }
    }

    private static MediaStorageUnavailableException failure(String action, String container, String blobName, RuntimeException ex) {
        String status = ex instanceof BlobStorageException storage ? " HTTP " + storage.getStatusCode() + " " + storage.getErrorCode() : "";
        log.warn("Media storage {} of {}/{} failed: {}{}", action, container, blobName, ex.getClass().getSimpleName(), status);
        return new MediaStorageUnavailableException("Media storage " + action + " failed");
    }
}
