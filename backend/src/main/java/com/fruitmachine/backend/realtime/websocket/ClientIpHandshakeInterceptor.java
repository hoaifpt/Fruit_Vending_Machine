package com.fruitmachine.backend.realtime.websocket;

import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/** Keeps the client address (behind the trusted proxy) for the limit of unauthenticated connections; the request is gone afterwards. */
@RequiredArgsConstructor
public class ClientIpHandshakeInterceptor implements HandshakeInterceptor {
    static final String CLIENT_IP = "realtime.clientIp";
    private final ClientIpResolver resolver;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) {
        attributes.put(CLIENT_IP, request instanceof ServletServerHttpRequest servlet ? resolver.resolve(servlet.getServletRequest()) : "");
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) {
    }
}
