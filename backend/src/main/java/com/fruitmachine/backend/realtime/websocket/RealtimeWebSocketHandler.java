package com.fruitmachine.backend.realtime.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.realtime.config.RealtimeProperties;
import com.fruitmachine.backend.realtime.service.RealtimeStats;
import com.fruitmachine.backend.security.jwt.AccessTokenAuthenticator;
import jakarta.websocket.Session;
import java.io.IOException;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * The client's side of the protocol: AUTH first, and AUTH again with a new token of the same user. Nothing the client sends is logged (it
 * contains the access token).
 */
@Slf4j
@RequiredArgsConstructor
public class RealtimeWebSocketHandler extends TextWebSocketHandler {
    static final int MAX_MESSAGE_BYTES = 8 * 1024;
    private static final String CONNECTION = "realtime.connection";
    /** Tomcat's own limit of one blocking send (20 s by default). */
    private static final String TOMCAT_SEND_TIMEOUT = "org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT";

    private final RealtimeProperties properties;
    private final RealtimeSessions sessions;
    private final RealtimeStats stats;
    private final AccessTokenAuthenticator tokens;
    private final ObjectMapper json;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        session.setTextMessageSizeLimit(MAX_MESSAGE_BYTES);
        session.setBinaryMessageSizeLimit(MAX_MESSAGE_BYTES);
        if (session instanceof NativeWebSocketSession wrapper && wrapper.getNativeSession(Session.class) instanceof Session socket)
            socket.getUserProperties().put(TOMCAT_SEND_TIMEOUT, properties.sendTimeout().toMillis());
        var connection = new RealtimeConnection(new ConcurrentWebSocketSessionDecorator(session, (int) properties.sendTimeout().toMillis(),
                properties.sendBufferBytes()), String.valueOf(session.getAttributes().get(ClientIpHandshakeInterceptor.CLIENT_IP)));
        if (!sessions.open(connection)) {
            session.close(RealtimeCloseStatus.TOO_MANY_CONNECTIONS);
            return;
        }
        session.getAttributes().put(CONNECTION, connection);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        var connection = connection(session);
        if (connection == null) return;
        JsonNode body = parse(message.getPayload());
        boolean auth = body != null && "AUTH".equals(body.path("type").asText());
        if (auth && body.path("accessToken").isTextual()) authenticate(connection, body.path("accessToken").asText());
        // Once authenticated, message types this version does not know are ignored.
        else if (auth || connection.identity == null) reject(connection, RealtimeCloseStatus.UNAUTHENTICATED);
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        var connection = connection(session);
        if (connection != null && connection.identity == null) reject(connection, RealtimeCloseStatus.UNAUTHENTICATED);
    }

    @Override
    protected void handlePongMessage(WebSocketSession session, PongMessage message) {
        var connection = connection(session);
        if (connection != null) connection.lastPongNanos = System.nanoTime();
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        var connection = connection(session);
        if (connection != null) sessions.end(connection, CloseStatus.SESSION_NOT_RELIABLE);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var connection = connection(session);
        if (connection != null) sessions.remove(connection);
    }

    private void authenticate(RealtimeConnection connection, String token) {
        try {
            long endings;
            do {
                endings = sessions.endings();
                var access = tokens.authenticate(token);
                var user = access.user();
                if (user.isMustChangePassword()) {
                    reject(connection, RealtimeCloseStatus.PASSWORD_CHANGE_REQUIRED);
                    return;
                }
                if (connection.identity != null && !connection.identity.userId().equals(user.getId())) {
                    reject(connection, RealtimeCloseStatus.UNAUTHENTICATED);
                    return;
                }
                var identity = new RealtimeConnection.Identity(user.getId(),
                        user.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toUnmodifiableSet()), access.expiresAt());
                switch (sessions.bind(connection, identity)) {
                    case GONE -> {
                        return;
                    }
                    case TOO_MANY -> {
                        sessions.end(connection, RealtimeCloseStatus.TOO_MANY_CONNECTIONS);
                        return;
                    }
                    case OK -> { }
                }
                // Locked or password changed between reading the account and binding the connection: read it again.
            } while (endings != sessions.endings());
        } catch (AuthenticationException ex) {
            reject(connection, RealtimeCloseStatus.UNAUTHENTICATED);
            return;
        } catch (RuntimeException ex) {
            // For example the database: not the token's fault, the client retries later.
            log.warn("Realtime authentication failed: {}", ex.getClass().getSimpleName());
            sessions.end(connection, CloseStatus.SERVER_ERROR);
            return;
        }
        try {
            connection.send(new TextMessage("{\"type\":\"READY\",\"heartbeatSeconds\":" + properties.heartbeat().toSeconds() + "}"));
            connection.markReady();
        } catch (IOException | RuntimeException ex) {
            sessions.end(connection, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    private void reject(RealtimeConnection connection, CloseStatus status) {
        stats.failedAuth.increment();
        sessions.end(connection, status);
    }

    private JsonNode parse(String payload) {
        try {
            return json.readTree(payload);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private static RealtimeConnection connection(WebSocketSession session) {
        return (RealtimeConnection) session.getAttributes().get(CONNECTION);
    }
}
