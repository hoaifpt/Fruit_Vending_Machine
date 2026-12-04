package com.fruitmachine.backend.media.config;

/** Test access to the package-private dev fallback of {@link AzureBlobConfig}. */
public final class AzureBlobConfigAccess {
    private AzureBlobConfigAccess() {
    }

    public static MediaProperties withDevelopmentDefault(MediaProperties properties, boolean dev) {
        return AzureBlobConfig.withDevelopmentDefault(properties, dev);
    }
}
