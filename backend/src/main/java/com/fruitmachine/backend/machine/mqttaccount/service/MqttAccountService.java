package com.fruitmachine.backend.machine.mqttaccount.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.exception.ServiceUnavailableException;
import com.fruitmachine.backend.machine.mqttaccount.dto.MqttAccountResponse;
import com.fruitmachine.backend.machine.mqttaccount.dto.MqttAccountSecretResponse;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.mqtt.BrokerAccounts;
import com.fruitmachine.backend.mqtt.BrokerControlException;
import com.fruitmachine.backend.security.permission.Permissions;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/**
 * An administrator creates, resets and removes the broker account of a machine. No transaction spans the broker call; the audit row (never the
 * password) is written once the broker has confirmed the change.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MqttAccountService {
    // Typed on a phone: no capitals and no look-alikes (0/o, 1/l/i). 12 characters = 59 bits.
    static final String ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz";
    static final int GENERATED_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MachineRepository machines;
    // Absent when MQTT is disabled.
    private final ObjectProvider<BrokerAccounts> broker;
    private final AuditWriter audit;

    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MqttAccountResponse get(UUID machineId) {
        String code = code(machineId);
        BrokerAccounts.State state = call(accounts -> accounts.usable(code) ? accounts.state(code) : BrokerAccounts.State.MISSING);
        return new MqttAccountResponse(machineId, code, state != BrokerAccounts.State.MISSING, state == BrokerAccounts.State.ENABLED);
    }

    /** @param requested the password to set, or null to generate one */
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MqttAccountSecretResponse create(UUID machineId, String requested) {
        String code = code(machineId);
        String password = requested == null ? generate() : requested;
        boolean created = call(accounts -> {
            if (!accounts.usable(code)) throw new ConflictException(ErrorCode.MACHINE_CODE_NOT_USABLE, Map.of("machineCode", code),
                    "The machine code cannot be a broker account: only letters, digits, - and _ are allowed");
            return accounts.create(code, password);
        });
        if (!created) throw new ConflictException(ErrorCode.MQTT_ACCOUNT_EXISTS, Map.of("machineCode", code), "The machine already has a broker account");
        audited(AuditActions.MACHINE_MQTT_ACCOUNT_CREATED, machineId, code);
        return new MqttAccountSecretResponse(machineId, code, password);
    }

    /** @param requested the password to set, or null to generate one */
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MqttAccountSecretResponse resetPassword(UUID machineId, String requested) {
        String code = code(machineId);
        String password = requested == null ? generate() : requested;
        if (!call(accounts -> accounts.usable(code) && accounts.setPassword(code, password))) throw missing();
        audited(AuditActions.MACHINE_MQTT_PASSWORD_RESET, machineId, code);
        return new MqttAccountSecretResponse(machineId, code, password);
    }

    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MqttAccountResponse delete(UUID machineId) {
        String code = code(machineId);
        if (!call(accounts -> accounts.usable(code) && accounts.delete(code))) throw missing();
        audited(AuditActions.MACHINE_MQTT_ACCOUNT_DELETED, machineId, code);
        return new MqttAccountResponse(machineId, code, false, false);
    }

    private String code(UUID machineId) {
        return machines.findById(machineId).orElseThrow(() -> new ResourceNotFoundException("Machine not found")).getCode();
    }

    private <T> T call(Function<BrokerAccounts, T> action) {
        BrokerAccounts accounts = broker.getIfAvailable();
        try {
            if (accounts == null) throw new BrokerControlException("MQTT is disabled");
            return action.apply(accounts);
        } catch (BrokerControlException ex) {
            log.warn("Broker account command failed: {}", ex.getMessage());
            throw new ServiceUnavailableException(ErrorCode.MQTT_ACCOUNTS_UNAVAILABLE, "Broker accounts cannot be managed right now; try again later");
        }
    }

    private void audited(String action, UUID machineId, String code) {
        audit.write(action, AuditActions.MACHINE, machineId, null, JsonNodeFactory.instance.objectNode().put("machineCode", code));
        log.info("{} for machine {}", action, code);
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException(ErrorCode.MQTT_ACCOUNT_NOT_FOUND + ": the machine has no broker account");
    }

    private static String generate() {
        var password = new StringBuilder(GENERATED_LENGTH);
        for (int i = 0; i < GENERATED_LENGTH; i++) password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return password.toString();
    }
}
