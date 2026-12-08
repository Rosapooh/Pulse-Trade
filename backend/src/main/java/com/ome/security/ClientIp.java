package com.ome.security;

import jakarta.servlet.http.HttpServletRequest;

/** The client's address for rate limiting. */
public final class ClientIp {

    private ClientIp() {
    }

    /**
     * The LAST entry of X-Forwarded-For when present: the address our own proxy (nginx, Render)
     * saw and appended. Earlier entries are supplied by the client and could be forged.
     */
    public static String of(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            return hops[hops.length - 1].trim();
        }
        return request.getRemoteAddr();
    }
}
