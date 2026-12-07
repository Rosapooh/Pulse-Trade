package com.ome.config;

import com.ome.security.StompAuthChannelInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP over WebSocket at {@code /ws}.
 *
 * <pre>
 * /topic/orderbook.{symbol}   public  L2 book deltas (OrderBookResponse)
 * /topic/trades.{symbol}      public  trade prints (TradeResponse)
 * /user/queue/orders          private the authenticated user's order updates (OrderResponse)
 * </pre>
 *
 * Uses Spring's in-memory simple broker; Phase 10 can swap in an external broker (RabbitMQ)
 * for horizontal scaling without changing publishers.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final OmeProperties properties;
    private final StompAuthChannelInterceptor authInterceptor;

    public WebSocketConfig(OmeProperties properties, StompAuthChannelInterceptor authInterceptor) {
        this.properties = properties;
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOrigins(properties.cors().allowedOrigins().toArray(String[]::new));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authInterceptor);
    }

    @Configuration
    static class InterceptorConfig {
        @Bean
        StompAuthChannelInterceptor stompAuthChannelInterceptor(JwtDecoder jwtDecoder) {
            return new StompAuthChannelInterceptor(jwtDecoder);
        }
    }
}
