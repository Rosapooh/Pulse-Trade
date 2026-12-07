package com.ome.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenServiceTest {

    private static final SecretKey KEY = key("test-secret-0123456789abcdef-0123456789");
    private final InMemoryUserDetailsManager users = new InMemoryUserDetailsManager(
            User.withUsername("alice").password("{noop}alice123").roles("TRADER").build(),
            User.withUsername("disabled").password("{noop}x").disabled(true).roles("TRADER").build());

    private static SecretKey key(String secret) {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    private static JwtDecoder decoder(SecretKey key) {
        NimbusJwtDecoder d = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        d.setJwtValidator(JwtValidators.createDefaultWithIssuer(JwtTokenService.ISSUER));
        return d;
    }

    private JwtTokenService service(Clock clock) {
        return new JwtTokenService(users, PasswordEncoderFactories.createDelegatingPasswordEncoder(),
                new NimbusJwtEncoder(new ImmutableSecret<>(KEY)), Duration.ofHours(1), clock);
    }

    @Test
    void issuesTokenWithSubjectIssuerAndExpiry() {
        var response = service(Clock.systemUTC()).issue("alice", "alice123");

        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(3600);

        Jwt jwt = decoder(KEY).decode(response.accessToken());
        assertThat(jwt.getSubject()).isEqualTo("alice");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(JwtTokenService.ISSUER);
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void wrongPasswordUnknownUserAndDisabledUserAllFailTheSameWay() {
        JwtTokenService service = service(Clock.systemUTC());

        assertThatThrownBy(() -> service.issue("alice", "wrong")).isInstanceOf(BadCredentialsException.class)
                .hasMessage("Invalid username or password");
        assertThatThrownBy(() -> service.issue("mallory", "x")).isInstanceOf(BadCredentialsException.class)
                .hasMessage("Invalid username or password");
        assertThatThrownBy(() -> service.issue("disabled", "x")).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        String token = service(Clock.systemUTC()).issue("alice", "alice123").accessToken();

        assertThatThrownBy(() -> decoder(key("another-secret-0123456789abcdef-012345")).decode(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        Clock threeHoursAgo = Clock.fixed(Instant.now().minus(Duration.ofHours(3)), ZoneOffset.UTC);
        String token = service(threeHoursAgo).issue("alice", "alice123").accessToken();

        assertThatThrownBy(() -> decoder(KEY).decode(token)).isInstanceOf(JwtException.class);
    }
}
