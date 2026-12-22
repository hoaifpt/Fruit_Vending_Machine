package com.fruitmachine.backend.mqtt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.config.properties.MqttProperties;
import com.fruitmachine.backend.mqtt.contract.MachineChannel;
import com.fruitmachine.backend.mqtt.contract.MachineTopic;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Machine accounts on the broker (username = machine code), managed over the backend's own MQTT connection with Mosquitto's Dynamic Security
 * plugin: no broker restart and no access to the broker host. The broker is the only store of the accounts; passwords are never kept,
 * logged or read back. Each account has its own role {@code machine-<code>}: the rights of a machine in infra/mosquitto/acl.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.mqtt.enabled", havingValue = "true")
public class BrokerAccounts {
    // One topic level without wildcards, and what the staff portal of the firmware accepts.
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final List<String> WRITES =
            List.of(MachineChannel.EVENTS, MachineChannel.STATUS, MachineChannel.HEARTBEAT, MachineChannel.TELEMETRY);

    private final MqttMachineGateway gateway;
    private final MqttProperties properties;
    private final ObjectMapper json;

    public enum State { MISSING, ENABLED, DISABLED }

    /** Whether the machine code can be a broker account; the backend's own account is never one. */
    public boolean usable(String machineCode) {
        return USERNAME.matcher(machineCode).matches() && !machineCode.equalsIgnoreCase(properties.username());
    }

    public State state(String machineCode) {
        JsonNode answer = send(command("getClient").put("username", machineCode)).get(0);
        if (missing(answer, "Client not found")) return State.MISSING;
        return answer.at("/data/client/disabled").asBoolean(false) ? State.DISABLED : State.ENABLED;
    }

    /** @return false when the account already exists (nothing changed) */
    public boolean create(String machineCode, String password) {
        ObjectNode role = command("createRole").put("rolename", role(machineCode));
        ArrayNode acls = role.putArray("acls");
        allow(acls, "subscribeLiteral", machineCode, MachineChannel.COMMANDS);
        WRITES.forEach(channel -> allow(acls, "publishClientSend", machineCode, channel));
        ObjectNode client = command("createClient").put("username", machineCode).put("password", password);
        client.putArray("roles").addObject().put("rolename", role(machineCode));
        JsonNode answers = send(role, client);
        missing(answers.get(0), "Role already exists"); // left by an interrupted creation: the same rights
        return !missing(answers.get(1), "Client already exists");
    }

    /** The broker drops the machine's connection; it comes back with the new password only. @return false when there is no account */
    public boolean setPassword(String machineCode, String password) {
        return !missing(send(command("setClientPassword").put("username", machineCode).put("password", password)).get(0), "Client not found");
    }

    /** The broker drops the machine's connection. @return false when there is no account */
    public boolean delete(String machineCode) {
        JsonNode answers = send(command("deleteClient").put("username", machineCode), command("deleteRole").put("rolename", role(machineCode)));
        missing(answers.get(1), "Role not found");
        return !missing(answers.get(0), "Client not found");
    }

    private static String role(String machineCode) {
        return "machine-" + machineCode;
    }

    private void allow(ArrayNode acls, String type, String machineCode, String channel) {
        acls.addObject().put("acltype", type).put("topic", MachineTopic.of(properties.topicRoot(), machineCode, channel)).put("priority", 0).put("allow", true);
    }

    private ObjectNode command(String name) {
        return json.createObjectNode().put("command", name);
    }

    private JsonNode send(ObjectNode... commands) {
        JsonNode answers = gateway.control(List.of(commands));
        if (answers.size() != commands.length) throw new BrokerControlException("the broker answered " + answers.size() + " of " + commands.length + " commands");
        return answers;
    }

    /** True for the expected refusal; any other error of the broker is a failure. */
    private static boolean missing(JsonNode answer, String expected) {
        String error = answer.path("error").asText("");
        if (error.isEmpty()) return false;
        if (error.equals(expected)) return true;
        throw new BrokerControlException(answer.path("command").asText() + ": " + error);
    }
}
