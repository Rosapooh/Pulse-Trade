package com.ome.security;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;

/**
 * Authenticates STOMP connections and authorizes subscriptions.
 *
 * <ul>
 *   <li><b>CONNECT</b>: an optional {@code Authorization: Bearer <jwt>} native header. Without it
 *       the session is anonymous; with an invalid token the connection is refused.</li>
 *   <li><b>SUBSCRIBE</b>: {@code /topic/**} (public market data) is open to everyone;
 *       {@code /user/**} (private order updates) requires an authenticated session.
 *       Anything else is refused.</li>
 *   <li><b>SEND</b>: refused. Orders go through the REST API, which gives clear responses.</li>
 * </ul>
 */
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private final JwtDecoder jwtDecoder;

    public StompAuthChannelInterceptor(JwtDecoder jwtDecoder) {
        this.jwtDecoder = jwtDecoder;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message; // heartbeats etc.
        }
        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT) {
            authenticate(accessor);
        } else if (command == StompCommand.SUBSCRIBE) {
            authorizeSubscription(accessor);
        } else if (command == StompCommand.SEND) {
            throw new MessageDeliveryException("Sending messages is not supported; use the REST API");
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || header.isBlank()) {
            return; // anonymous: public topics only
        }
        if (!header.startsWith("Bearer ")) {
            throw new MessageDeliveryException("Authorization header must be 'Bearer <token>'");
        }
        try {
            Jwt jwt = jwtDecoder.decode(header.substring("Bearer ".length()).trim());
            accessor.setUser(new JwtAuthenticationToken(jwt, List.of(), jwt.getSubject()));
        } catch (JwtException e) {
            throw new MessageDeliveryException("Invalid or expired token");
        }
    }

    private static void authorizeSubscription(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (destination == null) {
            throw new MessageDeliveryException("Subscription destination is required");
        }
        if (destination.startsWith("/topic/")) {
            return;
        }
        if (destination.startsWith("/user/")) {
            if (accessor.getUser() == null) {
                throw new MessageDeliveryException("Authentication required for " + destination);
            }
            return;
        }
        throw new MessageDeliveryException("Unknown destination " + destination);
    }
}
