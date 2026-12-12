package com.fruitmachine.backend.common.exception;

/** 410: the link was valid once (issue #113: an expired order report link). */
public class GoneException extends RuntimeException {
    public GoneException(String message) {
        super(message);
    }
}
