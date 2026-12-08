package com.ome.security;

import com.ome.persistence.UserRepository;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.Locale;
import java.util.Map;

/**
 * Users from configuration (e.g. operators set in environment variables) first, then the traders
 * who signed up on the website, stored in the database.
 */
public class AccountUserDetailsService implements UserDetailsService {

    private final Map<String, String> configured;
    private final UserRepository registered;

    /** @param configured username → password with an encoder prefix ({bcrypt}…, {noop}… in dev) */
    public AccountUserDetailsService(Map<String, String> configured, UserRepository registered) {
        this.configured = Map.copyOf(configured);
        this.registered = registered;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        String password = configured.get(username);
        String name = username;
        if (password == null) {
            name = username.trim().toLowerCase(Locale.ROOT);
            password = registered.passwordHash(name)
                    .orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
        }
        return User.withUsername(name).password(password).roles("TRADER").build();
    }

    public boolean isConfigured(String username) {
        return configured.keySet().stream().anyMatch(u -> u.equalsIgnoreCase(username));
    }
}
