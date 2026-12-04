package com.fruitmachine.backend.media.storage;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test profile only (no connection string): blobs in a map, fake URLs. {@link #setAvailable(boolean)} simulates an outage. Other profiles
 * fail at startup without a connection string, so this never runs in a deployment.
 */
public class InMemoryMediaStorage implements MediaStorage {
    public static final String BASE_URL = "https://media.test.invalid";

    public record StoredBlob(byte[] bytes, String contentType, String cacheControl) {
    }

    private final Map<String, StoredBlob> blobs = new ConcurrentHashMap<>();
    private final String catalogContainer;
    private final String privateContainer;
    private final Clock clock;
    private volatile boolean available = true;

    public InMemoryMediaStorage(String catalogContainer, String privateContainer, Clock clock) {
        this.catalogContainer = catalogContainer;
        this.privateContainer = privateContainer;
        this.clock = clock;
    }

    @Override
    public void put(String container, String blobName, byte[] bytes, String contentType, String cacheControl) {
        check("upload");
        if (blobs.putIfAbsent(key(container, blobName), new StoredBlob(bytes.clone(), contentType, cacheControl)) != null) {
            throw new MediaStorageUnavailableException("Media storage upload failed");
        }
    }

    @Override
    public void delete(String container, String blobName) {
        check("delete");
        blobs.remove(key(container, blobName));
    }

    @Override
    public URI publicUrl(String blobName) {
        return URI.create(BASE_URL + "/" + catalogContainer + "/" + blobName);
    }

    @Override
    public URI signedReadUrl(String blobName, Duration ttl) {
        check("sign");
        return URI.create(BASE_URL + "/" + privateContainer + "/" + blobName + "?se=" + clock.instant().plus(ttl).getEpochSecond()
                + "&sp=r&sig=test-signature");
    }

    @Override
    public List<String> list(String container) {
        check("list");
        String prefix = container + "/";
        return blobs.keySet().stream().filter(k -> k.startsWith(prefix)).map(k -> k.substring(prefix.length())).toList();
    }

    @Override
    public void ensureContainers() {
        // Nothing to create.
    }

    public Optional<StoredBlob> get(String container, String blobName) {
        return Optional.ofNullable(blobs.get(key(container, blobName)));
    }

    public boolean contains(String container, String blobName) {
        return blobs.containsKey(key(container, blobName));
    }

    /** Test hook: put a blob that has no media_files row (orphan check). */
    public void putRaw(String container, String blobName, byte[] bytes) {
        blobs.put(key(container, blobName), new StoredBlob(bytes.clone(), "application/octet-stream", null));
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public void clear() {
        blobs.clear();
        available = true;
    }

    private void check(String action) {
        if (!available) throw new MediaStorageUnavailableException("Media storage " + action + " failed");
    }

    private static String key(String container, String blobName) {
        return container + "/" + blobName;
    }
}
