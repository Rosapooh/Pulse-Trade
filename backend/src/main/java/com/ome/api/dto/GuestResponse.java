package com.ome.api.dto;

/**
 * A new guest account. The browser keeps username and password, so it can sign the same guest in
 * again later (tokens expire).
 */
public record GuestResponse(String username, String password, String accessToken, String tokenType, long expiresIn) {

    @Override
    public String toString() {
        return "GuestResponse[username=" + username + ", password=***]";
    }
}
