package com.ome.security;

import com.ome.api.dto.TokenResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Checks a username/password and issues a signed HS256 JWT. The token subject is the
 * username, which is also the trading account id.
 */
public class JwtTokenService {

    public static final String ISSUER = "order-matching-engine";

    private final UserDetailsService users;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder encoder;
    private final Duration ttl;
    private final Clock clock;

    public JwtTokenService(UserDetailsService users, PasswordEncoder passwordEncoder, JwtEncoder encoder,
                           Duration ttl, Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.encoder = encoder;
        this.ttl = ttl;
        this.clock = clock;
    }

    /** @throws BadCredentialsException for an unknown user or wrong password (same error for both) */
    public TokenResponse issue(String username, String password) {
        UserDetails user;
        try {
            user = users.loadUserByUsername(username);
        } catch (UsernameNotFoundException e) {
            throw new BadCredentialsException("Invalid username or password");
        }
        if (!user.isEnabled() || !passwordEncoder.matches(password, user.getPassword())) {
            throw new BadCredentialsException("Invalid username or password");
        }
        return tokenResponseFor(user.getUsername());
    }

    /** A token for an account that is already authenticated (e.g. just registered). */
    public TokenResponse tokenResponseFor(String username) {
        return new TokenResponse(tokenFor(username), "Bearer", ttl.toSeconds());
    }

    String tokenFor(String subject) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(subject)
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
