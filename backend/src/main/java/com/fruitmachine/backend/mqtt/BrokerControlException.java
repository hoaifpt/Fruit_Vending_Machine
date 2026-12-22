package com.fruitmachine.backend.mqtt;

/** The broker did not carry out an account command (not connected, plugin off, no answer in time). The message never holds a password. */
public class BrokerControlException extends RuntimeException {
    public BrokerControlException(String message) {
        super(message);
    }
}
