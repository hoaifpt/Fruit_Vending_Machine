package com.fruitmachine.backend.realtime.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Issue #183. Only enabled and allowedOrigins are configured per environment; the other values are the ones of the contract. */
@ConfigurationProperties("app.realtime")
public record RealtimeProperties(boolean enabled, String allowedOrigins, Duration authTimeout, Duration heartbeat, Duration coalesceWindow,
        Duration topicOnlyInterval, Integer queueCapacity, Duration sendTimeout, Integer sendBufferBytes, Integer connectionsPerUser, Integer connectionsPerKiosk,
        Integer pendingConnectionsPerIp) {
    public RealtimeProperties {
        allowedOrigins = allowedOrigins == null ? "" : allowedOrigins.strip();
        authTimeout = authTimeout == null ? Duration.ofSeconds(5) : authTimeout;
        heartbeat = heartbeat == null ? Duration.ofSeconds(25) : heartbeat;
        coalesceWindow = coalesceWindow == null ? Duration.ofMillis(300) : coalesceWindow;
        topicOnlyInterval = topicOnlyInterval == null ? Duration.ofSeconds(5) : topicOnlyInterval;
        queueCapacity = queueCapacity == null ? 10_000 : queueCapacity;
        sendTimeout = sendTimeout == null ? Duration.ofSeconds(5) : sendTimeout;
        sendBufferBytes = sendBufferBytes == null ? 64 * 1024 : sendBufferBytes;
        connectionsPerUser = connectionsPerUser == null ? 10 : connectionsPerUser;
        connectionsPerKiosk = connectionsPerKiosk == null ? 3 : connectionsPerKiosk;
        pendingConnectionsPerIp = pendingConnectionsPerIp == null ? 10 : pendingConnectionsPerIp;
        if (enabled) requireOrigins(allowedOrigins);
    }

    public List<String> allowedOriginList() {
        return split(allowedOrigins);
    }

    private static List<String> split(String origins) {
        return Arrays.stream(origins.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private static void requireOrigins(String origins) {
        var list = split(origins);
        if (list.isEmpty()) throw new IllegalArgumentException("REALTIME_ALLOWED_ORIGINS must name the web origin(s) when REALTIME_ENABLED=true");
        for (String origin : list)
            if (!origin.matches("https?://[^*/\\s]+"))
                throw new IllegalArgumentException("REALTIME_ALLOWED_ORIGINS must be exact origins such as https://app.example.com (no wildcard, no path)");
    }
}
