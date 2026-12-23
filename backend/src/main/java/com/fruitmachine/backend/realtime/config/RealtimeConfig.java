package com.fruitmachine.backend.realtime.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import com.fruitmachine.backend.machine.kiosk.service.KioskCredentialService;
import com.fruitmachine.backend.machine.kiosk.service.KioskLastUsedRecorder;
import com.fruitmachine.backend.realtime.service.RealtimeBroadcaster;
import com.fruitmachine.backend.realtime.service.RealtimeEventListener;
import com.fruitmachine.backend.realtime.service.RealtimeStats;
import com.fruitmachine.backend.realtime.service.RealtimeWorkers;
import com.fruitmachine.backend.realtime.websocket.ClientIpHandshakeInterceptor;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.realtime.websocket.RealtimeWebSocketHandler;
import com.fruitmachine.backend.security.jwt.AccessTokenAuthenticator;
import com.fruitmachine.backend.security.jwt.JwtService;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHandlerMapping;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;

/**
 * Everything of the channel exists only when it is enabled. The endpoint is mapped by hand instead of with @EnableWebSocket: that annotation
 * declares a (null) TaskScheduler bean, which makes Spring Boot drop the scheduler shared by the @Scheduled jobs and the maintenance commands.
 * For the same reason the channel's own threads are wrapped in {@link RealtimeWorkers} and are no Executor / TaskScheduler beans.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.realtime.enabled", havingValue = "true")
@EnableConfigurationProperties(RealtimeProperties.class)
public class RealtimeConfig {
    public static final String PATH = "/ws/v1/realtime";

    @Bean
    RealtimeStats realtimeStats() {
        return new RealtimeStats();
    }

    @Bean(destroyMethod = "close")
    RealtimeWorkers realtimeWorkers() {
        return new RealtimeWorkers();
    }

    @Bean
    RealtimeSessions realtimeSessions(RealtimeProperties properties, RealtimeWorkers workers, RealtimeStats stats, Clock clock) {
        return new RealtimeSessions(properties, workers, stats, clock);
    }

    @Bean
    RealtimeBroadcaster realtimeBroadcaster(RealtimeProperties properties, RealtimeSessions sessions, RealtimeWorkers workers, RealtimeStats stats,
            ObjectMapper json, Clock clock) {
        return new RealtimeBroadcaster(properties, sessions, workers, stats, json, clock);
    }

    @Bean
    RealtimeEventListener realtimeEventListener(RealtimeBroadcaster broadcaster, RealtimeSessions sessions) {
        return new RealtimeEventListener(broadcaster, sessions);
    }

    @Bean
    HandlerMapping realtimeHandlerMapping(RealtimeProperties properties, RealtimeSessions sessions, RealtimeStats stats, ObjectMapper json,
            JwtService tokens, CustomUserDetailsService users, com.fruitmachine.backend.auth.repository.RefreshTokenRepository logins, KioskCredentialService kiosks, KioskLastUsedRecorder lastUsed, ClientIpResolver clientIps) {
        var handler = new RealtimeWebSocketHandler(properties, sessions, stats, new AccessTokenAuthenticator(tokens, users, logins), kiosks, lastUsed, json);
        var endpoint = new WebSocketHttpRequestHandler(handler, new DefaultHandshakeHandler());
        endpoint.setHandshakeInterceptors(List.of(new OriginHandshakeInterceptor(properties.allowedOriginList()), new ClientIpHandshakeInterceptor(clientIps)));
        var mapping = new WebSocketHandlerMapping();
        mapping.setOrder(1);
        mapping.setUrlMap(Map.of(PATH, endpoint));
        return mapping;
    }
}
