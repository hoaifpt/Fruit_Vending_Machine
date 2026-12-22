package com.fruitmachine.backend.realtime;

import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #183: off by default. Every other integration test runs the business flows in this state. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=false"})
class RealtimeDisabledIntegrationTest extends AbstractCoreIntegrationTest {
    @LocalServerPort int port;
    @Autowired ApplicationContext context;

    @Test
    void thereIsNoEndpointAndNoBean() {
        assertThat(RealtimeClient.refusedStatus(port, RealtimeClient.ORIGIN)).isEqualTo(404);
        assertThat(context.getBeansOfType(RealtimeSessions.class)).isEmpty();
    }
}
