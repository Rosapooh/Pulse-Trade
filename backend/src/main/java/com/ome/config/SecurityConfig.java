package com.ome.config;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.ome.persistence.UserRepository;
import com.ome.security.AccountUserDetailsService;
import com.ome.security.JwtTokenService;
import com.ome.security.RateLimiter;
import com.ome.security.RegistrationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.List;

/**
 * Stateless JWT security.
 *
 * <pre>
 * Public:         POST /api/auth/token, GET /api/instruments/**, /api/orderbook/**, /api/trades/**,
 *                 /ws (STOMP does its own auth), /actuator/health, /actuator/info
 * Authenticated:  /api/orders/** and everything else
 * </pre>
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable()) // stateless bearer tokens, no cookies
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/auth/token", "/api/auth/register", "/api/auth/guest").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/instruments/**", "/api/orderbook/**", "/api/trades/**", "/api/reference/**").permitAll()
                        // /actuator/prometheus: scraped inside the private network; nginx does not expose it
                        // the website itself, when this app serves it (single-service hosting, e.g. Render)
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/assets/**", "/favicon.svg").permitAll()
                        .requestMatchers("/ws/**", "/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(rs -> rs.jwt(Customizer.withDefaults()));
        return http.build();
    }

    @Bean
    public SecretKey jwtSigningKey(OmeProperties properties) {
        byte[] secret = properties.security().jwt().secret().getBytes(StandardCharsets.UTF_8);
        return new SecretKeySpec(secret, "HmacSHA256");
    }

    @Bean
    public JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSigningKey));
    }

    @Bean
    public JwtDecoder jwtDecoder(SecretKey jwtSigningKey) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(JwtTokenService.ISSUER));
        return decoder;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        // Accepts {bcrypt}, {noop}, ... prefixes so dev and prod can configure passwords differently.
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    public UserRepository userRepository(JdbcTemplate jdbc) {
        return new UserRepository(jdbc);
    }

    /** Configured users (environment) first, then traders who signed up on the website. */
    @Bean
    public AccountUserDetailsService userDetailsService(OmeProperties properties, UserRepository users) {
        Map<String, String> configured = new LinkedHashMap<>();
        properties.security().users().forEach(u -> configured.put(u.username(), u.password()));
        return new AccountUserDetailsService(configured, users);
    }

    @Bean
    public RegistrationService registrationService(UserRepository users, AccountUserDetailsService userDetails,
            PasswordEncoder passwordEncoder, JwtTokenService tokens, OmeProperties properties, Clock clock,
            @Value("${ome.security.registration.per-client-per-hour:5}") int perClientPerHour,
            @Value("${ome.security.registration.per-hour:300}") int perHour) {
        Set<String> reserved = new HashSet<>(properties.accounts().unlimited());
        reserved.add(properties.marketMaker().account());
        return new RegistrationService(users, userDetails, passwordEncoder, tokens, reserved,
                new RateLimiter(perClientPerHour, Duration.ofHours(1), clock),
                new RateLimiter(perHour, Duration.ofHours(1), clock), clock);
    }

    /** Failed sign-ins allowed per client address in 10 minutes before it is throttled. */
    @Bean
    public RateLimiter failedLoginLimiter(Clock clock,
            @Value("${ome.security.failed-logins-per-10-minutes:20}") int failedLogins) {
        return new RateLimiter(failedLogins, Duration.ofMinutes(10), clock);
    }

    @Bean
    public JwtTokenService jwtTokenService(UserDetailsService users, PasswordEncoder passwordEncoder,
                                           JwtEncoder jwtEncoder, OmeProperties properties, Clock clock) {
        return new JwtTokenService(users, passwordEncoder, jwtEncoder, properties.security().jwt().ttl(), clock);
    }
}
