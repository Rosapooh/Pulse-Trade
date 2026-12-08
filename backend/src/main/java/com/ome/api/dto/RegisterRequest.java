package com.ome.api.dto;

import jakarta.validation.constraints.NotBlank;

/** Sign-up: choose a username and password. */
public record RegisterRequest(@NotBlank String username, @NotBlank String password) {

    @Override
    public String toString() {
        return "RegisterRequest[username=" + username + ", password=***]";
    }
}
