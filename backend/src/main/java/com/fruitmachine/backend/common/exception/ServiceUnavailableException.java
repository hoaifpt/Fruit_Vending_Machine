package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 503: a service the operation needs (e.g. the MQTT broker) does not answer; retry later. */
public class ServiceUnavailableException extends ApiException {
    public ServiceUnavailableException(ErrorCode code, String message) {
        super(code, Map.of(), message, List.of());
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}
