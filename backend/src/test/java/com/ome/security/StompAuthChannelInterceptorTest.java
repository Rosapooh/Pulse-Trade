package com.ome.security;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StompAuthChannelInterceptorTest {

    /** Accepts "good-token" for alice, rejects everything else. */
    private final JwtDecoder decoder = token -> {
        if (!token.equals("good-token")) {
            throw new JwtException("bad token");
        }
        return Jwt.withTokenValue(token).header("alg", "HS256").subject("alice")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    };
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(decoder);

    private static Message<byte[]> frame(StompCommand command, String destination, String authHeader, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (authHeader != null) {
            accessor.setNativeHeader("Authorization", authHeader);
        }
        if (user != null) {
            accessor.setUser(user);
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static Principal userOf(Message<?> message) {
        return MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class).getUser();
    }

    private static Principal alice() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject("alice").build();
        return new JwtAuthenticationToken(jwt, List.of(), "alice");
    }

    @Test
    void connectWithValidTokenAuthenticatesSession() {
        Message<?> msg = frame(StompCommand.CONNECT, null, "Bearer good-token", null);

        interceptor.preSend(msg, null);

        assertThat(userOf(msg)).isNotNull();
        assertThat(userOf(msg).getName()).isEqualTo("alice");
    }

    @Test
    void connectWithoutTokenIsAnonymous() {
        Message<?> msg = frame(StompCommand.CONNECT, null, null, null);

        assertThatCode(() -> interceptor.preSend(msg, null)).doesNotThrowAnyException();
        assertThat(userOf(msg)).isNull();
    }

    @Test
    void connectWithInvalidOrMalformedTokenIsRefused() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Bearer bad", null), null))
                .isInstanceOf(MessageDeliveryException.class);
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Basic abc", null), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void anyoneMaySubscribeToPublicTopics() {
        assertThatCode(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/trades.BTC-USD", null, null), null))
                .doesNotThrowAnyException();
    }

    @Test
    void privateQueuesRequireAuthentication() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/orders", null, null), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessageContaining("Authentication required");
        assertThatCode(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/orders", null, alice()), null))
                .doesNotThrowAnyException();
    }

    @Test
    void unknownDestinationsAndSendAreRefused() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/app/orders", null, alice()), null))
                .isInstanceOf(MessageDeliveryException.class);
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, null, null, alice()), null))
                .isInstanceOf(MessageDeliveryException.class);
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SEND, "/app/orders", null, alice()), null))
                .isInstanceOf(MessageDeliveryException.class);
    }
}
