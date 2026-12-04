package com.fruitmachine.backend.media.storage;

import java.net.URI;
import java.time.Duration;
import java.util.List;

/**
 * Issue #80: object storage of images. {@link AzureBlobMediaStorage} in every deployment (Azurite locally), {@link InMemoryMediaStorage}
 * only in the test profile. Failures surface as {@link MediaStorageUnavailableException}. Implementations never log the connection
 * string, account key or SAS tokens: container and blob name only.
 */
public interface MediaStorage {
    /** Uploads a new immutable blob; an existing blob of the same name is never overwritten. */
    void put(String container, String blobName, byte[] bytes, String contentType, String cacheControl);

    /** Deletes the blob if it exists. */
    void delete(String container, String blobName);

    /** Stable anonymous URL of a blob of the public catalog container. */
    URI publicUrl(String blobName);

    /** Read-only, short-lived signed URL of a blob of the private container. */
    URI signedReadUrl(String blobName, Duration ttl);

    /** Every blob name of the container (orphan check). */
    List<String> list(String container);

    /** Creates the catalog (anonymous blob read) and private containers when missing (dev profile only). */
    void ensureContainers();
}
