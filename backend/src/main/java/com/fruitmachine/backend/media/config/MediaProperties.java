package com.fruitmachine.backend.media.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Issue #80, {@code app.media.*}. The connection string (account key) is a secret: it is never logged, and {@link #toString()} hides it.
 *
 * @param connectionString AZURE_STORAGE_CONNECTION_STRING; required outside the test profile
 * @param publicBaseUrl base URL of the catalog container (MEDIA_PUBLIC_BASE_URL); blank = the container URL of the account
 * @param signedUrlTtl lifetime of the read-only SAS URLs of private images
 * @param timeout connect / read / write / response timeout of one storage call
 * @param maxTries attempts per storage call (SDK exponential retry)
 * @param softDeleteRetention how long the blobs of a soft-deleted image stay before the cleanup job removes them
 * @param migrateReportPhotos run the one-off move of BYTEA customer report photos at startup
 */
@ConfigurationProperties("app.media")
public record MediaProperties(
        String connectionString,
        String publicBaseUrl,
        @DefaultValue("catalog") String catalogContainer,
        @DefaultValue("private") String privateContainer,
        @DefaultValue("PT5M") Duration signedUrlTtl,
        @DefaultValue("PT10S") Duration timeout,
        @DefaultValue("4") int maxTries,
        @DefaultValue("P7D") Duration softDeleteRetention,
        @DefaultValue("false") boolean migrateReportPhotos) {

    public MediaProperties {
        if (catalogContainer == null || catalogContainer.isBlank() || privateContainer == null || privateContainer.isBlank()
                || catalogContainer.equals(privateContainer)) {
            throw new IllegalArgumentException("app.media.catalog-container and app.media.private-container must be two different names");
        }
        if (signedUrlTtl == null || signedUrlTtl.isNegative() || signedUrlTtl.isZero() || signedUrlTtl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("app.media.signed-url-ttl must be positive and at most 1 hour");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("app.media.timeout must be positive");
        if (maxTries < 1 || maxTries > 10) throw new IllegalArgumentException("app.media.max-tries must be between 1 and 10");
        if (softDeleteRetention == null || softDeleteRetention.isNegative()) {
            throw new IllegalArgumentException("app.media.soft-delete-retention must not be negative");
        }
    }

    public MediaProperties withConnectionString(String value) {
        return new MediaProperties(value, publicBaseUrl, catalogContainer, privateContainer, signedUrlTtl, timeout, maxTries, softDeleteRetention,
                migrateReportPhotos);
    }

    public boolean hasConnectionString() {
        return connectionString != null && !connectionString.isBlank();
    }

    @Override
    public String toString() {
        return "MediaProperties[connectionString=" + (hasConnectionString() ? "***" : "<unset>") + ", publicBaseUrl=" + publicBaseUrl
                + ", catalogContainer=" + catalogContainer + ", privateContainer=" + privateContainer + ", signedUrlTtl=" + signedUrlTtl
                + ", timeout=" + timeout + ", maxTries=" + maxTries + ", softDeleteRetention=" + softDeleteRetention
                + ", migrateReportPhotos=" + migrateReportPhotos + "]";
    }
}
