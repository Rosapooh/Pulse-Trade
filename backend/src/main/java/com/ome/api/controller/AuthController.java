package com.ome.api.controller;

import com.ome.api.dto.TokenRequest;
import com.ome.api.dto.TokenResponse;
import com.ome.security.JwtTokenService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JwtTokenService tokens;

    public AuthController(JwtTokenService tokens) {
        this.tokens = tokens;
    }

    /** Exchanges username/password for a bearer token. */
    @PostMapping("/token")
    public TokenResponse token(@Valid @RequestBody TokenRequest request) {
        return tokens.issue(request.username(), request.password());
    }
}
