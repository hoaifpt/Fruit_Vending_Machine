package com.fruitmachine.backend.realtime;

import com.fruitmachine.backend.realtime.config.RealtimeConfig;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.websocket.RealtimeCloseStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RealtimeDocumentationTest {
    private static final Path ROOT = Files.exists(Path.of("compose.yaml")) ? Path.of("") : Path.of("..");

    @Test
    void theContractNamesTheEndpointEveryTopicAndEveryCloseCode() throws Exception {
        String contract = Files.readString(ROOT.resolve("api-contract/realtime.md"));
        assertThat(contract).contains(RealtimeConfig.PATH);
        for (RealtimeTopic topic : RealtimeTopic.values()) assertThat(contract).contains("| `" + topic + "` |");
        for (var status : List.of(RealtimeCloseStatus.UNAUTHENTICATED, RealtimeCloseStatus.PASSWORD_CHANGE_REQUIRED, RealtimeCloseStatus.TOO_MANY_CONNECTIONS))
            assertThat(contract).contains("| " + status.getCode() + " |");
    }

    @Test
    void composeAndTheExampleEnvironmentPassBothVariables() throws Exception {
        for (String name : List.of("REALTIME_ENABLED", "REALTIME_ALLOWED_ORIGINS")) {
            assertThat(Files.readString(ROOT.resolve("compose.yaml"))).contains(name + ": ${" + name + ":-");
            assertThat(Files.readString(ROOT.resolve(".env.example"))).contains(name + "=");
        }
    }
}
