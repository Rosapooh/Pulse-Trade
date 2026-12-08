package com.ome.api.controller;

import com.ome.api.dto.GuestResponse;
import com.ome.api.dto.RegisterRequest;
import com.ome.api.dto.TokenRequest;
import com.ome.api.dto.TokenResponse;
import com.ome.exception.TooManyRequestsException;
import com.ome.security.ClientIp;
import com.ome.security.JwtTokenService;
import com.ome.security.RateLimiter;
import com.ome.security.RegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JwtTokenService tokens;
    private final RegistrationService registration;
    private final RateLimiter failedLogins;

    public AuthController(JwtTokenService tokens, RegistrationService registration, RateLimiter failedLoginLimiter) {
        this.tokens = tokens;
        this.registration = registration;
        this.failedLogins = failedLoginLimiter;
    }

    /** Exchanges username/password for a bearer token. Repeated failures from one address are throttled. */
    @PostMapping("/token")
    public TokenResponse token(@Valid @RequestBody TokenRequest request, HttpServletRequest http) {
        String client = ClientIp.of(http);
        if (!failedLogins.allowed(client)) {
            throw new TooManyRequestsException("Too many failed sign-in attempts; try again in a few minutes");
        }
        try {
            return tokens.issue(request.username(), request.password());
        } catch (BadCredentialsException e) {
            failedLogins.record(client);
            throw e;
        }
    }

    /** Creates an account and signs it in. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        return registration.register(request.username(), request.password(), ClientIp.of(http));
    }

    /** Creates a guest account (random name and password) and signs it in. */
    @PostMapping("/guest")
    @ResponseStatus(HttpStatus.CREATED)
    public GuestResponse guest(HttpServletRequest http) {
        RegistrationService.GuestAccount g = registration.guest(ClientIp.of(http));
        return new GuestResponse(g.username(), g.password(), g.token().accessToken(), g.token().tokenType(),
                g.token().expiresIn());
    }
}
