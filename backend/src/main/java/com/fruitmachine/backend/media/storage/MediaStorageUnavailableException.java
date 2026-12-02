package com.fruitmachine.backend.media.storage;

/** Storage could not be reached or refused the request; the API answers 503 MEDIA_STORAGE_UNAVAILABLE and the request rolls back. */
public class MediaStorageUnavailableException extends RuntimeException {
    public static final String CODE = "MEDIA_STORAGE_UNAVAILABLE";

    public MediaStorageUnavailableException(String message) {
        super(message);
    }
}
